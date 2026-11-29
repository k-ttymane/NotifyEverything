package com.notifyeverything;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.regex.*;

/** Runs as shell via Shizuku, or directly as an ADB app_process. */
public final class Engine {
    final StringBuilder out = new StringBuilder();
    int apps, channels, groups, ok, failed, noChannels, deleted, appOk, groupOk;
    Object service, defaultSound, audio;
    Class<?> iface, channel, group;
    Method list, listGroups, update, updateGroup, enabled, enable;
    final boolean apply;
    Engine(boolean apply) { this.apply=apply; }
    static Object call(Method m,Object receiver,Object... args) throws Exception {
        try { return m.invoke(receiver,args); } catch(InvocationTargetException e) {
            Throwable t=e.getCause(); if(t instanceof Exception) throw (Exception)t; throw new RuntimeException(t);
        }
    }
    static Object get(Object o,String method) throws Exception { return call(o.getClass().getMethod(method),o); }
    static Object set(Object o,String method,Class<?> type,Object val) throws Exception { return call(o.getClass().getMethod(method,type),o,val); }
    void line(String s) { out.append(s.replace('\r',' ')).append('\n'); }
    void error(String where,Throwable t) { failed++; line("FAILED "+where+" : "+t); }
    void init() throws Exception {
        Class<?> binder=Class.forName("android.os.IBinder");
        Object raw=call(Class.forName("android.os.ServiceManager").getMethod("getService",String.class),null,"notification");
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
    static List<?> command(String... args) throws Exception {
        Process p=new ProcessBuilder(args).redirectErrorStream(true).start(); List<String> lines=new ArrayList<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream()))) { String s; while((s=r.readLine())!=null) lines.add(s); }
        if(p.waitFor()!=0) throw new IOException(Arrays.toString(args)+" : "+lines); return lines;
    }
    List<?> items(Method m,String pkg,int uid,boolean includeDeleted) throws Exception {
        Object slice=call(m,service,pkg,uid,includeDeleted); return (List<?>)get(slice,"getList");
    }
    static String id(Object o) throws Exception {return (String)get(o,"getId");}
    static boolean ready(Object c) throws Exception {
        return ((Integer)get(c,"getImportance"))>=4 && (Boolean)get(c,"shouldVibrate") && get(c,"getSound")!=null && !get(c,"getSound").toString().isEmpty();
    }
    void app(String pkg,int uid,int user) {
        apps++; String key="u"+user+" "+pkg+" ("+uid+")";
        try {
            boolean active=(Boolean)call(enabled,service,pkg,uid);
            if(apply && !active) {
                try { call(enable,service,pkg,uid,true); } catch(Exception e) { line("App enable API: "+key+" : "+e); }
                if(!(Boolean)call(enabled,service,pkg,uid)) {
                    try { command("/system/bin/pm","grant","--user",String.valueOf(user),pkg,"android.permission.POST_NOTIFICATIONS"); }
                    catch(Exception e){ line("Permission grant: "+key+" : "+e); }
                }
            }
            if(apply) { if((Boolean)call(enabled,service,pkg,uid)) appOk++; else error(key+" app notifications",new Exception("Still disabled or permission not declared")); }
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
                        if((Integer)get(live,"getImportance")<4) set(live,"setImportance",int.class,4);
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
    String audit() {
        StringBuilder details=new StringBuilder();
        int usersSeen=0, packagesSeen=0, packagesAllowed=0, packagesDenied=0, noLive=0;
        int live=0, pass=0, notReady=0, deletedSeen=0, blockedGroups=0, errors=0;
        try {
            Pattern up=Pattern.compile("UserInfo\\{(\\d+):");
            Set<Integer> userIds=new TreeSet<>();
            for(Object l:command("/system/bin/pm","list","users")) {
                Matcher m=up.matcher(l.toString()); if(m.find())userIds.add(Integer.parseInt(m.group(1)));
                else if(!l.toString().trim().isEmpty()) details.append("USER_LIST_RAW ").append(l).append('\n');
            }
            if(userIds.isEmpty())throw new IOException("No Android user IDs found");
            Pattern pp=Pattern.compile("^package:(\\S+)\\s+uid:(\\d+)\\s*$");
            for(int user:userIds) {
                usersSeen++;
                Map<String,Integer> inventory=new TreeMap<>();
                try {
                    for(Object l:command("/system/bin/pm","list","packages","-U","--user",String.valueOf(user))) {
                        Matcher m=pp.matcher(l.toString().trim());
                        if(m.matches()) inventory.put(m.group(1),Integer.parseInt(m.group(2)));
                        else if(!l.toString().trim().isEmpty()) {errors++; details.append("UNPARSED_PACKAGE u").append(user).append(' ').append(l).append('\n');}
                    }
                    if(inventory.isEmpty())throw new IOException("Empty package inventory");
                }catch(Exception e){errors++;details.append("USER_ERROR u").append(user).append(' ').append(e).append('\n');continue;}
                details.append("USER u").append(user).append(" packages=").append(inventory.size()).append('\n');
                for(Map.Entry<String,Integer> entry:inventory.entrySet()) {
                    packagesSeen++; String pkg=entry.getKey(); int uid=entry.getValue(); String key="u"+user+" "+pkg+" ("+uid+")";
                    Boolean allowed=null; boolean groupRead=true; Map<String,Boolean> groupState=new HashMap<>();
                    try {allowed=(Boolean)call(enabled,service,pkg,uid); if(allowed)packagesAllowed++; else packagesDenied++;}
                    catch(Exception e){errors++;details.append("APP_PERMISSION_ERROR ").append(key).append(' ').append(e).append('\n');}
                    try {for(Object g:items(listGroups,pkg,uid,false)) {String gid=id(g); if(gid==null)continue; boolean blocked=(Boolean)get(g,"isBlocked"); groupState.put(gid,blocked); if(blocked)blockedGroups++; details.append("AUDIT_GROUP ").append(key).append(" / ").append(gid).append(" blocked=").append(blocked).append('\n');}}
                    catch(Exception e){errors++;groupRead=false;details.append("GROUP_READ_ERROR ").append(key).append(' ').append(e).append('\n');}
                    List<?> records;
                    try {records=items(list,pkg,uid,true);}
                    catch(Exception e){errors++;details.append("APP ").append(key).append(" enabled=").append(allowed).append(" channels=UNKNOWN error=").append(e).append('\n');continue;}
                    int appLive=0, appDeleted=0, appPass=0; boolean complete=true;
                    for(Object c:records) {
                        try {
                            if((Boolean)get(c,"isDeleted")){deletedSeen++;appDeleted++;details.append("DELETED ").append(key).append(" / ").append(id(c)).append('\n');continue;}
                            appLive++;live++;
                            String cid=id(c); int importance=(Integer)get(c,"getImportance"); boolean vibration=(Boolean)get(c,"shouldVibrate"); Object sound=get(c,"getSound"); String gid=(String)get(c,"getGroup");
                            boolean groupKnown=gid==null||(groupRead&&groupState.containsKey(gid)); boolean unblocked=gid==null||(groupKnown&&Boolean.FALSE.equals(groupState.get(gid)));
                            if(!groupKnown)errors++;
                            boolean good=Boolean.TRUE.equals(allowed)&&groupKnown&&unblocked&&importance>=4&&vibration&&sound!=null&&!sound.toString().isEmpty();
                            if(good){pass++;appPass++;}else notReady++;
                            details.append(good?"PASS ":"NOT_READY ").append(key).append(" / ").append(cid)
                                .append(" importance=").append(importance).append(" vibration=").append(vibration).append(" sound=").append(sound)
                                .append(" appEnabled=").append(allowed).append(" group=").append(gid).append(" groupUnblocked=").append(groupKnown?String.valueOf(unblocked):"UNKNOWN")
                                .append(" criticalImportanceLock=").append(optional(c,"isImportanceLockedByCriticalDeviceFunction"))
                                .append(" blockable=").append(optional(c,"isBlockable")).append(" userLockedFields=").append(optional(c,"getUserLockedFields"))
                                .append(" parent=").append(optional(c,"getParentChannelId")).append(" demoted=").append(optional(c,"isDemoted")).append('\n');
                        }catch(Exception e){errors++;complete=false;details.append("CHANNEL_READ_ERROR ").append(key).append(' ').append(e).append('\n');}
                    }
                    if(appLive==0&&complete)noLive++;
                    details.append("APP ").append(key).append(" enabled=").append(allowed).append(" live=").append(appLive).append(" deleted=").append(appDeleted).append(" fullyReady=").append(appPass).append(" complete=").append(complete).append('\n');
                }
            }
        }catch(Throwable e){errors++;details.append("AUDIT_FATAL ").append(e).append('\n');}
        return "FINAL READ-ONLY AUDIT (no settings changed by this pass)\n"
            +"Users queried: "+usersSeen+"\nPackages enumerated: "+packagesSeen+"\nPackages enabled: "+packagesAllowed+"\nPackages not enabled: "+packagesDenied
            +" (may not request notifications; not automatically a failure)\nPackages with zero live channels: "+noLive+"\nLive channels: "+live+"\nChannels with all requested settings and app/group enabled: "+pass
            +"\nChannels not ready: "+notReady+"\nDeleted channels (inactive): "+deletedSeen+"\nBlocked groups: "+blockedGroups+"\nAudit read/coverage errors: "+errors
            +"\nChannel audit status: "+(live>0&&live==pass&&notReady==0&&blockedGroups==0&&errors==0?"ALL ENUMERATED LIVE CHANNELS PASS; zero-channel packages and runtime delivery not certified":"INCOMPLETE — see NOT_READY and ERROR records")+"\n\n"+details;
    }
    String execute(){
        line(apply?"APPLY: High importance, sound, vibration; enable apps and groups":"PREVIEW: no requested changes");
        try {
            init(); if(!apply) return audit(); Pattern users=Pattern.compile("UserInfo\\{(\\d+):"); Set<Integer> ids=new TreeSet<>();
            for(Object s:command("/system/bin/pm","list","users")){Matcher m=users.matcher(s.toString());if(m.find())ids.add(Integer.parseInt(m.group(1)));}
            if(ids.isEmpty())throw new IOException("No Android users could be enumerated; aborting");
            Pattern packages=Pattern.compile("^package:(\\S+)\\s+uid:(\\d+)\\s*$");
            for(int user:ids)try {
                Map<String,Integer> pkgs=new TreeMap<>();
                for(Object s:command("/system/bin/pm","list","packages","-U","--user",String.valueOf(user))){Matcher m=packages.matcher(s.toString().trim());if(m.matches())pkgs.put(m.group(1),Integer.parseInt(m.group(2)));else line("PM "+s);}
                if(pkgs.isEmpty())throw new IOException("No packages returned");
                for(Map.Entry<String,Integer> e:pkgs.entrySet())app(e.getKey(),e.getValue(),user);
            }catch(Exception e){error("user "+user,e);}
        }catch(Throwable e){error("fatal",e);}
        return (service!=null?audit():"FINAL AUDIT NOT AVAILABLE\n")+"\n--- ORIGINAL APPLY LOG ---\nApps scanned: "+apps+"\nApps enabled verified: "+appOk+"\nChannels scanned: "+channels+"\nChannels verified High + sound + vibration: "+ok+"\nGroups scanned: "+groups+"; verified unblocked: "+groupOk+"\nApps with no live channels: "+noChannels+"\nDeleted channel records (not active): "+deleted+"\nErrors / unverified checks: "+failed+"\n\n"+out;
    }
    public static String run(boolean apply){return new Engine(apply).execute();}
    public static void main(String[] args){System.out.print(run(Arrays.asList(args).contains("--apply")));}
}
