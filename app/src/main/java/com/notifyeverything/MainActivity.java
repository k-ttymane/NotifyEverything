package com.notifyeverything;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.widget.*;
import android.view.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private TextView status, results; private Button preview, apply, connect, save;
    private IBulk remote; private boolean busy, binding; private String report="";
    private final Shizuku.OnRequestPermissionResultListener permission=(request,result)->{
        if(request==100 && result==PackageManager.PERMISSION_GRANTED) bind(); else if(request==100) status.setText("Shizuku permission denied.");
    };
    private final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){remote=IBulk.Stub.asInterface(binder);binding=false;status.setText("Connected to privileged service.");buttons();}
        public void onServiceDisconnected(ComponentName name){remote=null;binding=false;status.setText("Shizuku service disconnected. Reconnect to continue.");buttons();}
    };
    private Shizuku.UserServiceArgs args(){return new Shizuku.UserServiceArgs(new ComponentName(getPackageName(),BulkService.class.getName())).daemon(false).processNameSuffix("bulk").version(2);}
    @Override public void onCreate(Bundle b){super.onCreate(b); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(24,32,24,24);setContentView(root);
        TextView heading=new TextView(this);heading.setText("Notify Everything");heading.setTextSize(27);root.addView(heading);
        TextView desc=new TextView(this);desc.setText("All installed packages, including system apps and accessible profiles. Enable notifications and groups; High importance, sound and vibration for every live channel. Existing custom sounds are preserved.");root.addView(desc);
        status=new TextView(this);status.setText("Start Shizuku using Wireless debugging, then connect.");root.addView(status);
        connect=new Button(this);connect.setText("Connect to Shizuku");root.addView(connect);connect.setOnClickListener(v->authorize());
        preview=new Button(this);preview.setText("Audit all packages — no changes");root.addView(preview);preview.setOnClickListener(v->run(false));
        apply=new Button(this);apply.setText("Enable everything + pop up");root.addView(apply);apply.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Change every live channel?").setMessage("This enables previously blocked notifications and groups, including system apps, and may cause heavy noise or interruptions. There is no automatic undo. Continue?").setNegativeButton("Cancel",null).setPositiveButton("Apply",(d,w)->run(true)).show());
        save=new Button(this);save.setText("Save full report");root.addView(save);save.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("text/plain");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_TITLE,"notify-everything-report.txt");startActivityForResult(i,101);});
        ScrollView scroll=new ScrollView(this);results=new TextView(this);results.setTextIsSelectable(true);results.setTextSize(13);scroll.addView(results);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        Shizuku.addRequestPermissionResultListener(permission);buttons();
    }
    private void buttons(){connect.setEnabled(!busy&&!binding);preview.setEnabled(!busy&&remote!=null);apply.setEnabled(!busy&&remote!=null);save.setEnabled(!busy&&!report.isEmpty());}
    private void authorize(){try {if(!Shizuku.pingBinder()){status.setText("Shizuku is not running. Start it and return here.");return;}if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED)bind();else Shizuku.requestPermission(100);}catch(Exception e){status.setText(e.toString());}}
    private void bind(){if(binding||remote!=null)return;try{binding=true;buttons();status.setText("Connecting…");Shizuku.bindUserService(args(),connection);}catch(Exception e){binding=false;status.setText(e.toString());buttons();}}
    private void run(boolean change){if(busy||remote==null)return;busy=true;buttons();status.setText(change?"Applying and verifying; keep app open…":"Scanning…");IBulk r=remote;
        new Thread(()->{String result;try{int n=r.run(change);StringBuilder b=new StringBuilder(n);for(int off=0;off<n;){String s=r.readReport(off,16384);if(s.isEmpty())throw new IOException("Report truncated");b.append(s);off+=s.length();}result=b.toString();}catch(Exception e){result="Operation interrupted; some changes may already have occurred. Run a scan to verify.\n"+e;}
        final String finished=result;runOnUiThread(()->{if(isDestroyed())return;report=finished;busy=false;status.setText("Finished. Review verification and errors.");results.setText(report.length()>24000?report.substring(0,24000)+"\n[Display truncated. Save report for full details.]":report);buttons();});}).start();
    }
    @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==101&&result==RESULT_OK&&data!=null&&data.getData()!=null)try(OutputStream o=getContentResolver().openOutputStream(data.getData())){if(o==null)throw new IOException("No output stream");o.write(report.getBytes(StandardCharsets.UTF_8));Toast.makeText(this,"Report saved",Toast.LENGTH_SHORT).show();}catch(Exception e){status.setText(e.toString());}}
    @Override protected void onDestroy(){Shizuku.removeRequestPermissionResultListener(permission);if(!busy&&(remote!=null||binding))try{Shizuku.unbindUserService(args(),connection,true);}catch(Exception ignored){}super.onDestroy();}
}
