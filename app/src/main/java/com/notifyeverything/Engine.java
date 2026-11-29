package com.notifyeverything;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.regex.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;

/** Runs as shell via Shizuku, or directly as an ADB app_process. */
public final class Engine {
    final StringBuilder out = new StringBuilder();
    private static final int HIGH = 4;
    private static final int UID_RANGE = 100_000;
    private static final int PCC_OFFSET = 20_000;
    private static final int MAX_COMMAND_CHARS = 32 * 1024 * 1024;
    private static final int MAX_REPORT_CHARS = 12 * 1024 * 1024;
    private static final Pattern USER = Pattern.compile("UserInfo\\{(\\d+):");
    private static final Pattern PACKAGE = Pattern.compile("^package:([A-Za-z0-9_.]+)\\s+uid:(\\d+)\\s*$");
    private static final Pattern PREFERENCE = Pattern.compile("^\\s*AppSettings: ([A-Za-z0-9_.]+) \\((\\d+)\\)(?:\\s.*)?$");
    int apps, channels, groups, ok, failed, noChannels, deleted, appOk, groupOk;
    Object service, defaultSound, audio;
    Class<?> iface, channel, group;
    Method list, listGroups, update, updateGroup, enabled, enable;
    final boolean apply;
    private boolean ordinaryAuditReadable, pccAuditReadable, coverageMatches;
    private int ordinaryLive, ordinaryReady, pccLive, pccReady, independentLive;
    private int ordinaryBlockedGroups, pccBlockedGroups;
    Engine(boolean apply) { this.apply=apply; }
    // Resolve hidden APIs at runtime; unwrap invocation errors to retain Android diagnostics.
    static Object call(Method m,Object receiver,Object... args) throws Exception {
        try { return m.invoke(receiver,args); } catch(InvocationTargetException e) {
            Throwable t=e.getCause(); if(t instanceof Exception) throw (Exception)t; throw new RuntimeException(t);
        }
    }
    static Object get(Object o,String method) throws Exception { return call(o.getClass().getMethod(method),o); }
    static Object set(Object o,String method,Class<?> type,Object val) throws Exception { return call(o.getClass().getMethod(method,type),o,val); }
    // Do not allow an app-controlled channel ID to inject fake report records.
    static String safe(Object value) {
        String text = String.valueOf(value);
        StringBuilder clean = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || c == '\u2028' || c == '\u2029') clean.append(String.format("\\u%04x", (int)c));
            else clean.append(c);
        }
        return clean.toString();
    }
    void line(String s) { out.append(safe(s)).append('\n'); }
    void error(String where,Throwable t) { failed++; line("FAILED "+where+" : "+t); }
    void init() throws Exception {
        int processUid = (Integer) call(Class.forName("android.os.Process").getMethod("myUid"), null);
        if (processUid != 2000) throw new SecurityException("Only ADB shell execution is supported");
        Class<?> binder=Class.forName("android.os.IBinder");
        Object raw=call(Class.forName("android.os.ServiceManager").getMethod("getService",String.class),null,"notification");
        if(raw==null) throw new IOException("Notification service unavailable");
        iface=Class.forName("android.app.INotificationManager");
        service=call(Class.forName("android.app.INotificationManager$Stub").getMethod("asInterface",binder),null,raw);
        channel=Class.forName("android.app.NotificationChannel"); group=Class.forName("android.app.NotificationChannelGroup");
        list=iface.getMethod("getNotificationChannelsForPackage",String.class,int.class,boolean.class);
        listGroups=iface.getMethod("getNotificationChannelGroupsForPackage",String.class,int.class,boolean.class);
        update=iface.getMethod("updateNotificationChannelForPackage",String.class,int.class,channel);
        updateGroup=iface.getMethod("updateNotificationChannelGroupForPackage",String.class,int.class,group);
        enabled=iface.getMethod("areNotificationsEnabledForPackage",String.class,int.class);
        enable=iface.getMethod("setNotificationsEnabledForPackage",String.class,int.class,boolean.class);
        defaultSound=call(Class.forName("android.net.Uri").getMethod("parse",String.class),null,"content://settings/system/notification_sound");
        Class<?> b=Class.forName("android.media.AudioAttributes$Builder"); Object builder=b.getConstructor().newInstance();
        call(b.getMethod("setUsage",int.class),builder,5); call(b.getMethod("setContentType",int.class),builder,4);
        audio=call(b.getMethod("build"),builder);
    }
    /** Read subprocess output concurrently, with a deadline and a memory limit. */
    static List<String> command(String... args) throws Exception {
        Process process = new ProcessBuilder(args).redirectErrorStream(true).start();
        ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "notification-command-reader");
            t.setDaemon(true);
            return t;
        });
        Future<List<String>> output = reader.submit(() -> {
            List<String> lines = new ArrayList<>();
            int size = 0;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String row;
                while ((row = in.readLine()) != null) {
                    size += row.length() + 1;
                    if (size > MAX_COMMAND_CHARS) throw new IOException("Command output limit exceeded");
                    lines.add(row);
                }
            }
            return lines;
        });
        try {
            List<String> lines = output.get(60, TimeUnit.SECONDS);
            if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Command exit timed out");
            if (process.exitValue() != 0) throw new IOException(args[0] + " exit=" + process.exitValue());
            return lines;
        } finally {
            process.destroyForcibly();
            output.cancel(true);
            reader.shutdownNow();
        }
    }

    /** Strict inventory: unexpected output is an error, not an empty successful scan. */
    static Map<Integer, Map<String,Integer>> inventory() throws Exception {
        Map<Integer, Map<String,Integer>> result = new TreeMap<>();
        for (String row : command("/system/bin/pm", "list", "users")) {
            Matcher m = USER.matcher(row);
            if (m.find()) result.put(Integer.parseInt(m.group(1)), new TreeMap<>());
            else if (!row.trim().isEmpty() && !row.trim().equals("Users:"))
                throw new IOException("Unrecognized user inventory output");
        }
        if (result.isEmpty()) throw new IOException("No users found");
        for (Map.Entry<Integer, Map<String,Integer>> user : result.entrySet()) {
            for (String row : command("/system/bin/pm", "list", "packages", "-U", "--user", user.getKey().toString())) {
                if (row.trim().isEmpty()) continue;
                Matcher m = PACKAGE.matcher(row.trim());
                if (!m.matches()) throw new IOException("Unrecognized package inventory output for user " + user.getKey());
                int uid = Integer.parseInt(m.group(2));
                if (uid / UID_RANGE != user.getKey()) throw new IOException("UID/profile mismatch");
                if (user.getValue().put(m.group(1), uid) != null) throw new IOException("Duplicate package entry");
            }
            if (user.getValue().isEmpty()) throw new IOException("No packages for user " + user.getKey());
        }
        return result;
    }

    /** Parse only the installed PackagePreferences section, never active notification text.
     * Counts are used as an independent coverage check, not as an authorization mechanism.
     * Unknown UID pairs remain visible in the audit and are never modified. */
    static Map<String,Integer> dumpInventory(List<String> lines) throws IOException {
        Map<String,Integer> result = new TreeMap<>();
        boolean section = false, ended = false;
        String key = null;
        for (String row : lines) {
            if (row.trim().equals("PackagePreferences:")) { section = true; continue; }
            if (!section) continue;
            if (row.trim().equals("Restored without uid:")) { ended = true; break; }
            Matcher m = PREFERENCE.matcher(row);
            if (m.matches()) {
                key = m.group(1) + " " + m.group(2);
                if (result.put(key, 0) != null) throw new IOException("Duplicate notification preference pair");
            } else if (row.trim().startsWith("AppSettings:")) {
                throw new IOException("Unrecognized notification preference pair");
            } else if (row.trim().startsWith("NotificationChannel{")) {
                if (key == null) throw new IOException("Channel outside package record");
                if (row.contains(", mDeleted=false,")) result.put(key, result.get(key) + 1);
                else if (!row.contains(", mDeleted=true,")) throw new IOException("Unknown channel deletion state");
            }
        }
        if (!section || !ended || result.isEmpty()) throw new IOException("Unrecognized or empty notification preference section");
        return result;
    }

    /** Compare the independent service dump with fresh Binder channel reads for every pair. */
    String coverage() {
        coverageMatches = false;
        StringBuilder report = new StringBuilder("\n--- INDEPENDENT COVERAGE CHECK ---\n");
        int errors = 0, total = 0, matched = 0;
        try {
            Map<Integer, Map<String,Integer>> installed = inventory();
            Map<String,Integer> expected = dumpInventory(command("/system/bin/dumpsys", "notification"));
            Set<String> all = new TreeSet<>(expected.keySet());
            for (Map<String,Integer> pkgs : installed.values())
                for (Map.Entry<String,Integer> p : pkgs.entrySet()) all.add(p.getKey()+" "+p.getValue());
            for (String key : all) {
                int split = key.lastIndexOf(' ');
                String pkg = key.substring(0, split);
                int uid = Integer.parseInt(key.substring(split+1));
                int count = expected.getOrDefault(key, 0);
                total += count;
                Map<String,Integer> owners = installed.get(uid / UID_RANGE);
                Integer owner = owners == null ? null : owners.get(pkg);
                boolean ordinary = owner != null && owner == uid;
                boolean pcc = owner != null && uid % UID_RANGE >= 30000 && uid % UID_RANGE < 40000 && owner == uid - PCC_OFFSET;
                if (!ordinary && !pcc) {
                    if (count > 0) { errors++; report.append("UNMAPPED_LIVE_PAIR ").append(key).append(" dump=").append(count).append('\n'); }
                    continue;
                }
                try {
                    int actual = items(list, pkg, uid, false).size();
                    if (actual != count) { errors++; report.append("COUNT_MISMATCH ").append(key).append(" dump=").append(count).append(" binder=").append(actual).append('\n'); }
                    else matched += actual;
                } catch (Exception e) { errors++; report.append("COVERAGE_READ_ERROR ").append(key).append(' ').append(safe(e)).append('\n'); }
            }
        } catch (Exception e) { errors++; report.append("COVERAGE_ERROR ").append(safe(e)).append('\n'); }
        independentLive = total;
        coverageMatches = errors == 0 && total > 0 && total == matched;
        return report.append("Dump live channels: ").append(total).append("; matched counts: ").append(matched)
                .append("; coverage errors: ").append(errors).append("\nCoverage status: ")
                .append(errors == 0 && total > 0 && total == matched ? "COUNTS MATCH (not an atomic snapshot)" : "INCOMPLETE")
                .append('\n').toString();
    }

    List<?> items(Method m,String pkg,int uid,boolean includeDeleted) throws Exception {
        Object slice=call(m,service,pkg,uid,includeDeleted); return (List<?>)get(slice,"getList");
    }
    static String id(Object o) throws Exception {return (String)get(o,"getId");}
    static boolean ready(Object c) throws Exception {
        return ((Integer)get(c,"getImportance"))>=HIGH && (Boolean)get(c,"shouldVibrate") && get(c,"getSound")!=null && !get(c,"getSound").toString().isEmpty();
    }
    /** Apply only to an installed package and its enumerated live channels. */
    void app(String pkg,int uid,int user) {
        apps++; String key="u"+user+" "+pkg+" ("+uid+")";
        try {
            boolean active=(Boolean)call(enabled,service,pkg,uid);
            if(apply && !active) {
                try { call(enable,service,pkg,uid,true); } catch(Exception e) { line("App enable API: "+key+" : "+e); }

            }
            if(apply) { if((Boolean)call(enabled,service,pkg,uid)) appOk++; else error(key+" app notifications",new Exception("Not enabled; permission may be absent or fixed")); }
            else line("APP "+key+" enabled="+active);
        }catch(Exception e){error(key+" app permission",e);}
        try {
            for(Object g:items(listGroups,pkg,uid,false)) {
                if(id(g)==null) continue; groups++; String gid=id(g); boolean blocked=(Boolean)get(g,"isBlocked");
                if(!apply){ line("GROUP "+key+" "+gid+" blocked="+blocked); continue; }
                try {
                    if(blocked) {set(g,"setBlocked",boolean.class,false); call(updateGroup,service,pkg,uid,g);}
                }catch(Exception e){error(key+" group "+gid,e);}
            }
        }catch(Exception e){error(key+" group enumeration",e);}
        try {
            List<Object> all=new ArrayList<>();
            for(Object c:items(list,pkg,uid,true)) {
                if((Boolean)get(c,"isDeleted")){deleted++; continue;} all.add(c);
            }
            if(all.isEmpty())noChannels++;
            // Parent first, then conversation-specific channels.
            all.sort(Comparator.comparing(c->{try{return get(c,"getParentChannelId")!=null;}catch(Exception e){return false;}}));
            for(Object c:all){
                channels++; String cid=id(c); String ck=key+" / "+cid;
                try {
                    line("CHANNEL "+ck+" importance="+get(c,"getImportance")+" vibration="+get(c,"shouldVibrate")+" sound="+get(c,"getSound"));
                    if(!apply)continue;
                    // Retrieve current state after any parent propagation.
                    Object live=null; for(Object fresh:items(list,pkg,uid,false)) if(cid.equals(id(fresh))){live=fresh;break;}
                    if(live==null)throw new IllegalStateException("Channel no longer exists");
                    if(!ready(live)){
                        if((Integer)get(live,"getImportance")<HIGH) set(live,"setImportance",int.class,HIGH);
                        set(live,"enableVibration",boolean.class,true);
                        Object sound=get(live,"getSound");
                        if(sound==null || sound.toString().isEmpty()) call(channel.getMethod("setSound",Class.forName("android.net.Uri"),Class.forName("android.media.AudioAttributes")),live,defaultSound,audio);
                        call(update,service,pkg,uid,live);
                    }
                }catch(Exception e){error(ck,e);}
            }
            if(apply){
                Map<String,Object> actual=new HashMap<>(); for(Object c:items(list,pkg,uid,false)) actual.put(id(c),c);
                for(Object c:all){String cid=id(c); Object got=actual.get(cid); if(got!=null && ready(got)){ok++;line("VERIFIED "+key+" / "+cid);} else error(key+" / "+cid,new Exception("Not High + sound + vibration after update"));}
            }
        }catch(Exception e){error(key+" channel enumeration/verification",e);}
        if(apply)try {for(Object g:items(listGroups,pkg,uid,false)) if(id(g)!=null){if(!(Boolean)get(g,"isBlocked"))groupOk++;else error(key+" group "+id(g),new Exception("Still blocked"));}}catch(Exception e){error(key+" group verification",e);}
    }

    static String optional(Object o,String method) {
        try { return String.valueOf(get(o,method)); }
        catch(Exception e) { return "unknown("+e.getClass().getSimpleName()+")"; }
    }
    /** Read-only pass; permission, group and channel failures remain separately visible. */
    String audit() {
        ordinaryAuditReadable = false;
        StringBuilder details=new StringBuilder();
        int usersSeen=0, packagesSeen=0, packagesAllowed=0, packagesDenied=0, noLive=0;
        int live=0, pass=0, notReady=0, deletedSeen=0, blockedGroups=0, errors=0;
        try {
            for (Map.Entry<Integer, Map<String,Integer>> userEntry : inventory().entrySet()) {
                int user = userEntry.getKey();
                usersSeen++;
                Map<String,Integer> inventory = userEntry.getValue();
                details.append("USER u").append(user).append(" packages=").append(inventory.size()).append('\n');
                for(Map.Entry<String,Integer> entry:inventory.entrySet()) {
                    packagesSeen++; String pkg=entry.getKey(); int uid=entry.getValue(); String key="u"+user+" "+pkg+" ("+uid+")";
                    Boolean allowed=null; boolean groupRead=true; Map<String,Boolean> groupState=new HashMap<>();
                    try {allowed=(Boolean)call(enabled,service,pkg,uid); if(allowed)packagesAllowed++; else packagesDenied++;}
                    catch(Exception e){errors++;details.append("APP_PERMISSION_ERROR ").append(key).append(' ').append(safe(e)).append('\n');}
                    try {for(Object g:items(listGroups,pkg,uid,false)) {String gid=id(g); if(gid==null)continue; boolean blocked=(Boolean)get(g,"isBlocked"); groupState.put(gid,blocked); if(blocked)blockedGroups++; details.append("AUDIT_GROUP ").append(key).append(" / ").append(safe(gid)).append(" blocked=").append(blocked).append('\n');}}
                    catch(Exception e){errors++;groupRead=false;details.append("GROUP_READ_ERROR ").append(key).append(' ').append(safe(e)).append('\n');}
                    List<?> records;
                    try {records=items(list,pkg,uid,true);}
                    catch(Exception e){errors++;details.append("APP ").append(key).append(" enabled=").append(allowed).append(" channels=UNKNOWN error=").append(safe(e)).append('\n');continue;}
                    int appLive=0, appDeleted=0, appPass=0; boolean complete=allowed!=null&&groupRead;
                    for(Object c:records) {
                        try {
                            if((Boolean)get(c,"isDeleted")){deletedSeen++;appDeleted++;details.append("DELETED ").append(key).append(" / ").append(safe(id(c))).append('\n');continue;}
                            appLive++;live++;
                            String cid=id(c); int importance=(Integer)get(c,"getImportance"); boolean vibration=(Boolean)get(c,"shouldVibrate"); Object sound=get(c,"getSound"); String gid=(String)get(c,"getGroup");
                            boolean groupKnown=gid==null||(groupRead&&groupState.containsKey(gid)); boolean unblocked=gid==null||(groupKnown&&Boolean.FALSE.equals(groupState.get(gid)));
                            if(!groupKnown){errors++;complete=false;}
                            boolean good=Boolean.TRUE.equals(allowed)&&groupKnown&&unblocked&&importance>=HIGH&&vibration&&sound!=null&&!sound.toString().isEmpty();
                            if(good){pass++;appPass++;}else notReady++;
                            details.append(good?"PASS ":"NOT_READY ").append(key).append(" / ").append(safe(cid))
                                .append(" importance=").append(importance).append(" vibration=").append(vibration).append(" sound=").append(safe(sound))
                                .append(" appEnabled=").append(allowed).append(" group=").append(safe(gid)).append(" groupUnblocked=").append(groupKnown?String.valueOf(unblocked):"UNKNOWN")
                                .append(" criticalImportanceLock=").append(optional(c,"isImportanceLockedByCriticalDeviceFunction"))
                                .append(" blockable=").append(optional(c,"isBlockable")).append(" userLockedFields=").append(optional(c,"getUserLockedFields"))
                                .append(" parent=").append(safe(optional(c,"getParentChannelId"))).append(" demoted=").append(optional(c,"isDemoted")).append('\n');
                        }catch(Exception e){errors++;complete=false;details.append("CHANNEL_READ_ERROR ").append(key).append(' ').append(safe(e)).append('\n');}
                    }
                    if(appLive==0&&complete)noLive++;
                    details.append("APP ").append(key).append(" enabled=").append(allowed).append(" live=").append(appLive).append(" deleted=").append(appDeleted).append(" fullyReady=").append(appPass).append(" complete=").append(complete).append('\n');
                }
            }
        }catch(Exception e){errors++;details.append("AUDIT_FATAL ").append(safe(e)).append('\n');}
        ordinaryBlockedGroups = blockedGroups;
        ordinaryLive = live;
        ordinaryReady = pass;
        ordinaryAuditReadable = errors == 0;
        return "FINAL READ-ONLY AUDIT (no settings changed by this pass)\n"
            +"Users queried: "+usersSeen+"\nPackages enumerated: "+packagesSeen+"\nPackages enabled: "+packagesAllowed+"\nPackages not enabled: "+packagesDenied
            +" (may not request notifications; not automatically a failure)\nPackages with zero live channels: "+noLive+"\nLive channels: "+live+"\nChannels with all requested settings and app/group enabled: "+pass
            +"\nChannels not ready: "+notReady+"\nDeleted channels (inactive): "+deletedSeen+"\nBlocked groups: "+blockedGroups+"\nAudit read/coverage errors: "+errors
            +"\nChannel audit status: "+(live>0&&live==pass&&notReady==0&&blockedGroups==0&&errors==0?"ORDINARY ENUMERATED LIVE CHANNELS PASS; see separate PCC and coverage checks":"INCOMPLETE — see NOT_READY and ERROR records")+"\n\n"+details;
    }

    // PCC component processes can own independent channel records under UIDs
    // that pm list packages -U does not enumerate (Android 17, appId 30000..39999).
    // Use only real package/UID pairs from the notification service's own dump.
    // Do not create channels or change package permissions for these special UIDs.
    /** Inspect mapped PCC records. Never grant a runtime permission to a sandbox UID. */
    String pccPass(boolean modify) {
        pccAuditReadable = false;
        pccBlockedGroups = 0;
        StringBuilder report=new StringBuilder("\n--- PRIVATE COMPUTE CORE CHANNELS ---\n");
        int pairs=0, count=0, good=0, errors=0;
        try {
            Map<Integer, Map<String,Integer>> owners = inventory();
            Set<String> seen=new HashSet<>();
            for(Map.Entry<String,Integer> entry : dumpInventory(command("/system/bin/dumpsys","notification")).entrySet()) {
                String pair = entry.getKey();
                int split = pair.lastIndexOf(' ');
                String pkg = pair.substring(0, split);
                int uid = Integer.parseInt(pair.substring(split+1)), appId=uid%UID_RANGE, user=uid/UID_RANGE;
                if(appId<30000||appId>=40000)continue;
                if(!seen.add(pkg+" "+uid))continue;
                pairs++;
                try {
                    // A dump entry alone is insufficient authority for a write.
                    // Check the installed owner's exact package and UID mapping.
                    int ownerUid = uid - PCC_OFFSET;
                    Map<String,Integer> ownerPackages = owners.get(user);
                    if (ownerPackages == null || !Integer.valueOf(ownerUid).equals(ownerPackages.get(pkg)))
                        throw new IOException("PCC owner not found");
                    boolean ownerAllowed=(Boolean)call(enabled,service,pkg,ownerUid);
                    if (modify) {
                        for (Object g : items(listGroups, pkg, uid, false)) {
                            if (id(g) != null && (Boolean)get(g, "isBlocked")) {
                                try {
                                    set(g, "setBlocked", boolean.class, false);
                                    call(updateGroup, service, pkg, uid, g);
                                } catch (Exception e) {
                                    errors++; report.append("PCC_GROUP_UPDATE_ERROR ").append(safe(e)).append('\n');
                                }
                            }
                        }
                    }
                    List<?> before=items(list,pkg,uid,false);
                    if(before.size()!=entry.getValue())throw new IOException("PCC live channel count mismatch; compare against dump");
                    List<Object> ordered = new ArrayList<>(before);
                    ordered.sort(Comparator.comparing(c -> !"null".equals(optional(c, "getParentChannelId"))));
                    for(Object snapshot:ordered){
                        Object c = snapshot;
                        if (modify) {
                            c = null;
                            for (Object fresh : items(list,pkg,uid,false)) if (id(snapshot).equals(id(fresh))) { c=fresh; break; }
                            if (c == null) { errors++; report.append("PCC_CHANNEL_DISAPPEARED\n"); continue; }
                        }
                        String cid=id(c);
                        if(modify&&!ready(c)){
                            try {
                                if((Integer)get(c,"getImportance")<HIGH)set(c,"setImportance",int.class,HIGH);
                                set(c,"enableVibration",boolean.class,true);
                                Object sound=get(c,"getSound");
                                if(sound==null||sound.toString().isEmpty())call(channel.getMethod("setSound",Class.forName("android.net.Uri"),Class.forName("android.media.AudioAttributes")),c,defaultSound,audio);
                                call(update,service,pkg,uid,c);
                            }catch(Exception e){errors++;report.append("PCC_UPDATE_ERROR ").append(pkg).append(" uid=").append(uid).append(" / ").append(safe(cid)).append(" : ").append(safe(e)).append('\n');}
                        }
                    }
                    Map<String,Boolean> groupBlocked=new HashMap<>();
                    for(Object gr:items(listGroups,pkg,uid,false)){
                        if (id(gr) != null) {
                            boolean blocked = (Boolean)get(gr,"isBlocked");
                            groupBlocked.put(id(gr), blocked);
                            if (blocked) pccBlockedGroups++;
                        }
                    }
                    Map<String,Object> after=new LinkedHashMap<>();
                    for(Object c:items(list,pkg,uid,false))after.put(id(c),c);
                    for(Object c:before)if(!after.containsKey(id(c))){errors++;report.append("PCC_MISSING_AFTER ").append(pkg).append(" uid=").append(uid).append(" / ").append(safe(id(c))).append('\n');}
                    for(Object c:after.values()){
                        count++;
                        String gid=(String)get(c,"getGroup");
                        boolean groupOK=gid==null||Boolean.FALSE.equals(groupBlocked.get(gid));
                        if (gid != null && !groupBlocked.containsKey(gid)) errors++;
                        boolean channelReady=ready(c)&&ownerAllowed&&groupOK;
                        if(channelReady)good++;
                        report.append(channelReady?"PCC_CHANNEL_READY ":"PCC_CHANNEL_NOT_READY ").append(pkg).append(" uid=").append(uid).append(" / ").append(safe(id(c)))
                            .append(" importance=").append(get(c,"getImportance")).append(" vibration=").append(get(c,"shouldVibrate"))
                            .append(" sound=").append(safe(get(c,"getSound"))).append(" ownerPermission=").append(ownerAllowed)
                            .append(" groupUnblocked=").append(groupOK).append('\n');
                    }
                }catch(Exception e){errors++;report.append("PCC_ERROR ").append(pkg).append(" uid=").append(uid).append(" : ").append(safe(e)).append('\n');}
            }
            if(pairs==0)report.append("No PCC preference entries found; independent inventory still recommended.\n");
        }catch(Exception e){errors++;report.append("PCC_DISCOVERY_ERROR ").append(safe(e)).append('\n');}
        report.append("PCC pairs discovered: ").append(pairs).append("; live channels read: ").append(count)
            .append("; channel settings + owner permission ready: ").append(good).append("; errors: ").append(errors)
            .append(". These are separate from the ordinary package audit totals. Actual notification delivery is not certified.\n");
        pccLive = count;
        pccReady = good;
        pccAuditReadable = errors == 0;
        report.append("PCC audit status: ").append(errors == 0 && count == good ? "ENUMERATED SETTINGS PASS (owner permission only)" : "INCOMPLETE").append('\n');
        return report.toString();
    }

    // Report only; do not change DND, vibration intensity or global heads-up settings.
    private String globalSettings() {
        try {
            List<String> value = command("/system/bin/settings", "get", "global", "heads_up_notifications_enabled");
            return "Global heads-up override: " + safe(value) + " (null means no explicit override)\n";
        } catch (Exception e) {
            return "Global heads-up override: UNKNOWN (" + safe(e) + ")\n";
        }
    }

    private String fullAudit() {
        String details = audit() + pccPass(false) + coverage() + globalSettings();
        boolean accounted = ordinaryAuditReadable && pccAuditReadable && coverageMatches
                && ordinaryLive + pccLive == independentLive;
        boolean ready = accounted && ordinaryReady + pccReady == independentLive
                && ordinaryBlockedGroups == 0 && pccBlockedGroups == 0;
        return "COMBINED AUDIT — " + (ready ? "ENUMERATED CHANNEL SETTINGS PASS" : "INCOMPLETE")
                + "\nChannels accounted for: " + (ordinaryLive + pccLive) + " / " + independentLive
                + "\nChannel settings ready: " + (ordinaryReady + pccReady)
                + "\nIndependent counts match: " + accounted
                + "\nPCC uses owner permission as a proxy; app-only permissions and runtime delivery not certified.\n\n"
                + details;
    }

    /** Audit first, preflight the independent inventory, apply once, then audit again.
     * A baseline is diagnostic, not a restorable backup. Android may reject writes. */
    String execute() {
        String baseline;
        Map<Integer, Map<String,Integer>> installed;
        try {
            init();
            installed = inventory();
            baseline = fullAudit();
            if (!apply) return baseline;
            if (!coverageMatches || !ordinaryAuditReadable || !pccAuditReadable
                    || ordinaryLive + pccLive != independentLive || baseline.length() > MAX_REPORT_CHARS / 2) {
                return "APPLY ABORTED: preflight coverage/read errors; no changes requested.\n" + baseline;
            }
        } catch (Exception e) {
            return "PRECHECK FAILED; no changes requested: " + safe(e) + "\n";
        }
        for (Map.Entry<Integer,Map<String,Integer>> user : installed.entrySet()) {
            for (Map.Entry<String,Integer> pkg : user.getValue().entrySet()) {
                app(pkg.getKey(), pkg.getValue(), user.getKey());
            }
        }
        String pccApply = pccPass(true);
        return "FINAL STATE (read-only)\n" + fullAudit()
                + "\n--- APPLY LOG ---\n" + pccApply + out
                + "\n--- BEFORE STATE (not an undo backup) ---\n" + baseline;
    }

    public static String run(boolean apply) {
        String result = new Engine(apply).execute();
        if (result.length() > MAX_REPORT_CHARS) {
            return "REPORT LIMIT EXCEEDED; operation may have changed settings. Audit again.\n";
        }
        return result;
    }
    public static void main(String[] args) {
        if (args.length > 1 || (args.length == 1 && !"--apply".equals(args[0]))) {
            System.err.println("Usage: Engine [--apply]");
            System.exit(2);
        }
        System.out.print(run(args.length == 1));
    }
}
