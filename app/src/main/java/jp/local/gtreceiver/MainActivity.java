package jp.local.gtreceiver;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final String PERMISSION="jp.local.gtreceiver.USB_PERMISSION";
    private static final int EXPORT=20;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private UsbManager manager;
    private TextView status, values, log;
    private CheckBox force;
    private Spinner pages;
    private Button start, stop, scan, grant, save;
    private UsbDevice device;
    private volatile boolean running=false, busy=false, destroyed=false;
    private volatile File latest;
    private volatile long epoch;
    private int lines=0;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c, Intent i){
            if(PERMISSION.equals(i.getAction())) { note(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false)?"USB許可済み。診断またはDFU接続先確認へ進んでください。":"USB許可が得られませんでした。"); refresh(); }
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b); manager=(UsbManager)getSystemService(USB_SERVICE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        IntentFilter f=new IntentFilter(PERMISSION);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,f);
        ScrollView sc=new ScrollView(this); LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(24,32,24,32);sc.addView(root);setContentView(sc);
        addText(root,"GT Diagnostic Studio V2 (Android updater V1)",24);
        addText(root,"Studio V1専用。装着せずPixelにつないだまま計測。固定24項目の診断とローカルDFU更新。",15);
        status=addText(root,"未接続",16);
        scan=button(root,"USB再検出",this::refresh); grant=button(root,"USBアクセスを許可",this::permission);
        force=new CheckBox(this);force.setText("診断用IFの強制claimを許可（通常claim失敗時のみ）");root.addView(force);force.setOnCheckedChangeListener((buttonView,checked)->fwControls());
        pages=new Spinner(this);pages.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"全項目（2ページ交互）","入力・状態（ページ0）","分割・変換・DP情報（ページ1）"}));root.addView(pages);
        start=button(root,"一括計測開始（100ms間隔目標・10秒）",this::start);stop=button(root,"停止",()->{running=false;note("停止要求");});
        values=addText(root,"ページ0: -- / ページ1: --",20);
        save=button(root,"CSVを保存",this::export);
        button(root,"画面ログをコピー",()->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("GT diagnostic",log.getText()));Toast.makeText(this,"コピーしました",Toast.LENGTH_SHORT).show();});
        addUpdater(root);log=addText(root,"",13);log.setTextIsSelectable(true);refresh();
    }
    private TextView addText(LinearLayout r,String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setPadding(0,8,0,8);r.addView(t);return t;}
    private Button button(LinearLayout r,String s,Runnable action){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setOnClickListener(v->action.run());r.addView(b);return b;}
    private void note(String s){runOnUiThread(()->{if(destroyed)return;if(++lines>150){log.setText("");lines=1;}log.append(s+"\n");});}
    private void controls(){if(destroyed)return;scan.setEnabled(!busy);grant.setEnabled(!busy&&device!=null);force.setEnabled(!busy);pages.setEnabled(!busy);start.setEnabled(!busy&&device!=null&&manager.hasPermission(device));stop.setEnabled(busy&&running);save.setEnabled(!busy&&latest!=null);fwControls();}
    private void refresh(){if(busy||destroyed)return;device=null;int count=0;for(UsbDevice d:manager.getDeviceList().values()){note(String.format(Locale.US,"USB %04x:%04x IF数=%d",d.getVendorId(),d.getProductId(),d.getInterfaceCount()));if(d.getVendorId()==0x3941&&d.getProductId()==0xaf50)note(describe(d));if(d.getVendorId()==0x3941&&d.getProductId()==0xaf50){device=d;count++;}}if(count!=1)device=null;dfuDevice=findUnique(DFU_PID);if(device!=null&&dfuDevice!=null){device=null;dfuDevice=null;}if(dfuDevice==null||approvedProbe!=null&&!approvedProbe.startsWith(dfuDevice.getDeviceName()+"|"))approvedProbe=null;status.setText(dfuDevice!=null?("GT DFU (AF51) / USB許可="+manager.hasPermission(dfuDevice)):(device==null?"GT通常モード(3941:AF50)を1台接続してください":("GT検出 / USB許可="+manager.hasPermission(device))));controls();}
    private void permission(){if(device==null||busy)return;if(manager.hasPermission(device)){refresh();return;}Intent i=new Intent(PERMISSION).setPackage(getPackageName());int flags=PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0);manager.requestPermission(device,PendingIntent.getBroadcast(this,0,i,flags));}
    private void start(){if(busy||device==null||!manager.hasPermission(device))return;UsbDevice d=device;boolean allowForce=force.isChecked();int selection=pages.getSelectedItemPosition();busy=true;running=true;values.setText("計測開始…");controls();worker.execute(()->measure(d,allowForce,selection));}
    private void measure(UsbDevice d,boolean allowForce,int selection){
        UsbDeviceConnection conn=null;UsbInterface intf=null;boolean claimed=false;
        int ok=0,errors=0,p0=0,p1=0;long seq=0;epoch=SystemClock.elapsedRealtime();
        File file=new File(getFilesDir(),"GT_studio_"+System.currentTimeMillis()+".csv");
        try(BufferedWriter w=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file),StandardCharsets.UTF_8))){
            w.write("elapsed_ms,seq,status,tx_bytes,rx_bytes,requested_page,returned_marker,raw_hex");for(int j=0;j<12;j++)w.write(",w"+j);w.newLine();w.flush();latest=file;
            UsbEndpoint in=null,out=null;int hidMatches=0,bulkMatches=0;
            UsbInterface bulkIf=null;UsbEndpoint bulkIn=null,bulkOut=null;
            for(int j=0;j<d.getInterfaceCount();j++){
                UsbInterface f=d.getInterface(j);if(f.getAlternateSetting()!=0)continue;
                boolean hid=f.getInterfaceClass()==UsbConstants.USB_CLASS_HID&&f.getInterfaceSubclass()==0&&f.getInterfaceProtocol()==0;
                boolean bulk=f.getId()==1&&f.getInterfaceClass()==0x0a;
                if(!hid&&!bulk)continue;
                UsbEndpoint a=null,b=null,pixelIn=null,pixelOut=null;for(int k=0;k<f.getEndpointCount();k++){
                    UsbEndpoint e=f.getEndpoint(k);
                    if(hid&&e.getType()==UsbConstants.USB_ENDPOINT_XFER_INT&&e.getMaxPacketSize()==64){if(e.getAddress()==0x85)a=e;if(e.getAddress()==0x04)b=e;
                        if(f.getId()==0&&e.getAddress()==0x81)pixelIn=e;if(f.getId()==0&&e.getAddress()==0x02)pixelOut=e;}
                    if(bulk&&e.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK&&e.getMaxPacketSize()>=64){if(e.getAddress()==0x83)a=e;if(e.getAddress()==0x03)b=e;}
                }
                if(hid&&pixelIn!=null&&pixelOut!=null){hidMatches++;intf=f;in=pixelIn;out=pixelOut;}
                if(a!=null&&b!=null){if(hid){hidMatches++;intf=f;in=a;out=b;}else{bulkMatches++;bulkIf=f;bulkIn=a;bulkOut=b;}}
            }
            boolean useHid=hidMatches==1;
            if(hidMatches>1||(!useHid&&bulkMatches!=1))throw new IOException("既知のHID 02/81 (IF0), 04/85 または bulk 03/83 を一意に特定できません。送信中止。"+describe(d));
            if(!useHid){intf=bulkIf;in=bulkIn;out=bulkOut;}
            note(String.format(Locale.US,"選択: IF %d %s OUT %02x IN %02x",intf.getId(),useHid?"HID interrupt":"CDC bulk",out.getAddress(),in.getAddress()));
            conn=manager.openDevice(d);if(conn==null)throw new IOException("USB open失敗");
            claimed=conn.claimInterface(intf,false);if(!claimed&&allowForce){note("通常claim失敗。明示許可された強制claimを試行");claimed=conn.claimInterface(intf,true);}if(!claimed)throw new IOException("診断用IF claim失敗。公式アプリを閉じて再試行。必要な場合のみ強制claimを許可してください。");
            note("open成功。66 00の固定診断ページのみ読み出します。");
            epoch=SystemClock.elapsedRealtime();int consecutive=0;
            while(running&&SystemClock.elapsedRealtime()-epoch<10000){
                long tick=SystemClock.elapsedRealtime();seq++;int page=selection==0?(ok%2):selection-1;
                byte[] req=Packet.request();if(page==1){req[4]=0x47;req[5]=1;}byte[] response=new byte[64];int tx,rx=-1;
                if(useHid){
                    tx=-1;
                    try{
                        tx=interrupt(conn,out,req,true,300);
                        if(seq==1)note("HID OUT完了: TX="+tx+"/64");
                        if(tx==64)rx=interrupt(conn,in,response,false,500);
                    }catch(Exception ex){
                        errors++;long ms=SystemClock.elapsedRealtime()-epoch;
                        String reason=tx<0?"HID_OUT_EXCEPTION":"HID_IN_EXCEPTION";
                        writeRow(w,ms,seq,reason,tx,rx,page,response,false);w.flush();
                        note(reason+" TX="+tx+" RX="+rx+" : "+ex.getMessage());
                        running=false;break;
                    }
                }
                else {tx=conn.bulkTransfer(out,req,64,300);if(tx==64)rx=conn.bulkTransfer(in,response,64,500);}
                long ms=SystemClock.elapsedRealtime()-epoch;
                boolean signature=Packet.valid(response,rx);int marker=rx==64?(response[63]&255):-1;
                if(signature&&marker==9+page){
                    ok++;consecutive=0;if(page==0)p0++;else p1++;
                    writeRow(w,ms,seq,"OK",tx,rx,page,response,true);
                    final String msg=String.format(Locale.US,"ページ0: %d件 / ページ1: %d件\n最新ページ: %d / marker: %d\nw10: %d / w11: %d\n経過: %d ms",p0,p1,page,marker,Packet.u32(response,52),Packet.u32(response,56),ms);
                    runOnUiThread(()->{if(!destroyed)values.setText(msg);});
                }else{errors++;consecutive++;String reason=tx!=64?"TX_ERROR":rx<0?"RX_TIMEOUT":rx!=64?"RX_LENGTH":!signature?"BAD_SIGNATURE":"PAGE_MISMATCH";
                    writeRow(w,ms,seq,reason,tx,rx,page,response,false);note("#"+seq+" "+reason+" page="+page+" marker="+marker+" TX="+tx+" RX="+rx);if(consecutive>=3){note("連続3回失敗したため停止。ファームウェアの版も確認してください。");running=false;}}
                w.flush();long delay=100-(SystemClock.elapsedRealtime()-tick);if(delay>0&&running)SystemClock.sleep(delay);
            }
        }catch(Exception e){errors++;String detail="ERROR: "+e.getMessage();note(detail);try(BufferedWriter ew=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file,true),StandardCharsets.UTF_8))){ew.write(String.format(Locale.US,"%d,%d,\"%s\"",SystemClock.elapsedRealtime()-epoch,seq,detail.replace("\"","\"\"").replace("\n"," | ").replace("\r","")));for(int j=0;j<17;j++)ew.write(",");ew.newLine();}catch(IOException ignored){note("CSVエラー追記失敗");}}finally{if(conn!=null){try{if(claimed)conn.releaseInterface(intf);}finally{conn.close();}}running=false;busy=false;note("終了: 有効応答="+ok+" ページ0="+p0+" ページ1="+p1+" エラー="+errors+"。CSVを保存してください。");runOnUiThread(()->{if(!destroyed){status.setText("計測終了");controls();}});}
    }
    private static void writeRow(BufferedWriter w,long ms,long seq,String state,int tx,int rx,int page,byte[] r,boolean valid)throws IOException{
        int marker=rx==64?(r[63]&255):-1;
        w.write(String.format(Locale.US,"%d,%d,%s,%d,%d,%d,%d,%s",ms,seq,state,tx,rx,page,marker,Packet.hex(r,rx)));
        for(int j=0;j<12;j++){w.write(",");if(valid)w.write(Long.toString(Packet.u32(r,12+4*j)));}w.newLine();
    }
    private String describe(UsbDevice d){
        StringBuilder b=new StringBuilder();for(int i=0;i<d.getInterfaceCount();i++){
            UsbInterface f=d.getInterface(i);b.append(String.format(Locale.US,"\nIF id=%d alt=%d class=%02x sub=%02x proto=%02x",f.getId(),f.getAlternateSetting(),f.getInterfaceClass(),f.getInterfaceSubclass(),f.getInterfaceProtocol()));
            for(int j=0;j<f.getEndpointCount();j++){UsbEndpoint e=f.getEndpoint(j);b.append(String.format(Locale.US,"\n  EP=%02x type=%d max=%d interval=%d",e.getAddress(),e.getType(),e.getMaxPacketSize(),e.getInterval()));}
        }return b.toString();
    }
    private int interrupt(UsbDeviceConnection c,UsbEndpoint ep,byte[] bytes,boolean sending,long timeout) throws Exception {
        if(Build.VERSION.SDK_INT<26)throw new IOException("HID診断はAndroid 8以上が必要です");
        ByteBuffer buffer=ByteBuffer.allocateDirect(bytes.length);if(sending){buffer.put(bytes);buffer.flip();}
        UsbRequest r=new UsbRequest();boolean pending=false;
        try{if(!r.initialize(c,ep))throw new IOException("HID request initialize失敗");if(!r.queue(buffer))throw new IOException("HID request queue失敗");pending=true;
            UsbRequest done=c.requestWait(timeout);if(done!=r)throw new IOException("HID request完了不一致");pending=false;
            int n=buffer.position();if(!sending){buffer.flip();buffer.get(bytes,0,n);}return n;
        }catch(TimeoutException e){throw new IOException(sending?"HID OUT timeout":"HID IN timeout",e);}
        finally{if(pending)r.cancel();r.close();}
    }
    private void export(){if(busy||latest==null)return;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE,latest.getName());startActivityForResult(i,EXPORT);}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==PICK_FW){if(result==RESULT_OK&&data!=null&&data.getData()!=null)loadFirmware(new UriHolder(data.getData()));return;}if(request!=EXPORT||result!=RESULT_OK||data==null||data.getData()==null||latest==null)return;try(InputStream in=new FileInputStream(latest);OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out==null)throw new IOException("保存先を開けません");byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);note("CSV保存完了");}catch(Exception e){note("保存失敗: "+e.getMessage());}}
    @Override protected void onStop(){running=false;super.onStop();}
    @Override protected void onDestroy(){destroyed=true;running=false;unregisterReceiver(receiver);worker.shutdown();super.onDestroy();}
    // Local DFU updater: fixed GT 20261102 package family only.
    private static final int PICK_FW=21, VID=0x3941, NORMAL_PID=0xaf50, DFU_PID=0xaf51;
    private TextView fwInfo, fwProgress;
    private Button fwPick, fwEnter, fwProbe, fwFlash;
    private UsbDevice dfuDevice;
    private volatile FirmwarePackage fwPackage;
    private volatile String approvedProbe;
    private volatile boolean flashActive;
    private void addUpdater(LinearLayout root){
        addText(root,"Android ファームウェア更新（実験版）",22);
        addText(root,"GT 20261102系専用。装着せず、十分に充電してから開始。更新中はアプリを閉じず、ケーブルを抜かないでください。PC復旧手段を確保してください。",14);
        fwInfo=addText(root,"ZIP未選択",14);
        fwPick=button(root,"1. ファームウェアZIPを選択",()->{if(!busy){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");startActivityForResult(i,PICK_FW);}});
        fwEnter=button(root,"2. DFUへ移行（まだ書き込まない）",this::enterDfu);
        fwProbe=button(root,"3. DFUアクセス許可 / 接続先確認",this::probeDfu);
        fwFlash=button(root,"4. 確認済みZIPを書き込む",this::confirmFlash);
        fwProgress=addText(root,"更新待機中",16);
        addText(root,"純正に戻す場合も純正ZIPを選択して同じ手順。DFU移行後はUSB再許可が必要です。最初は手順3まででログを確認することを推奨します。",14);
    }
    private void fwControls(){
        if(fwPick==null)return;
        fwPick.setEnabled(!busy);fwEnter.setEnabled(!busy&&fwPackage!=null&&device!=null&&manager.hasPermission(device)&&force.isChecked());
        fwProbe.setEnabled(!busy&&dfuDevice!=null);
        fwFlash.setEnabled(!busy&&fwPackage!=null&&dfuDevice!=null&&manager.hasPermission(dfuDevice)&&approvedProbe!=null);
    }
    private void updateProgress(String s){runOnUiThread(()->{if(!destroyed)fwProgress.setText(s);});}
    private void finishTask(){busy=false;flashActive=false;runOnUiThread(()->{if(!destroyed)refresh();});}
    private UsbDevice findUnique(int pid){UsbDevice result=null;int n=0;for(UsbDevice d:manager.getDeviceList().values())if(d.getVendorId()==VID&&d.getProductId()==pid){result=d;n++;}return n==1?result:null;}
    private void requestDfuPermission(UsbDevice d){Intent i=new Intent(PERMISSION).setPackage(getPackageName());int flags=PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0);manager.requestPermission(d,PendingIntent.getBroadcast(this,1,i,flags));}
    private void loadFirmware(UriHolder h){
        if(busy)return;approvedProbe=null;fwPackage=null;busy=true;controls();fwInfo.setText("ZIPを検証中…");
        worker.execute(()->{try(InputStream in=getContentResolver().openInputStream(h.uri)){
            if(in==null)throw new IOException("ZIPを開けません");FirmwarePackage p=FirmwarePackage.parse(FirmwarePackage.readLimited(in,24*1024*1024));fwPackage=p;
            String desc=p.description();note(desc);runOnUiThread(()->{if(!destroyed)fwInfo.setText(desc);});
        }catch(Exception e){note("ZIP拒否: "+e.getMessage());runOnUiThread(()->{if(!destroyed)fwInfo.setText("ZIP検証失敗: "+e.getMessage());});}finally{finishTask();}});
    }
    private static final class UriHolder{final android.net.Uri uri;UriHolder(android.net.Uri u){uri=u;}}
    private void enterDfu(){
        if(busy||fwPackage==null||device==null||!manager.hasPermission(device)||!force.isChecked())return;
        final UsbDevice d=device;
        new AlertDialog.Builder(this).setTitle("DFUモードへ移行").setMessage("映像が止まります。まだ書き込みません。グラスを外し、PCでの純正復旧手段を用意してください。続けますか？").setNegativeButton("中止",null).setPositiveButton("DFUへ移行",(a,b)->{
            if(busy)return;approvedProbe=null;busy=true;controls();worker.execute(()->{
                UsbDeviceConnection c=null;UsbInterface f=null;boolean claimed=false;
                try{
                    UsbDevice current=findUnique(NORMAL_PID);if(current==null||!current.getDeviceName().equals(d.getDeviceName()))throw new IOException("通常USB接続が変化しました");
                    UsbEndpoint out=null;int matches=0;
                    for(int i=0;i<d.getInterfaceCount();i++){UsbInterface x=d.getInterface(i);if(x.getAlternateSetting()!=0||x.getInterfaceClass()!=3||x.getInterfaceSubclass()!=0||x.getInterfaceProtocol()!=0)continue;UsbEndpoint aout=null,ain=null;
                        for(int j=0;j<x.getEndpointCount();j++){UsbEndpoint e=x.getEndpoint(j);if(e.getType()!=3||e.getMaxPacketSize()!=64)continue;if((x.getId()==0&&e.getAddress()==2)||e.getAddress()==4)aout=e;if((x.getId()==0&&e.getAddress()==0x81)||e.getAddress()==0x85)ain=e;}
                        if(aout!=null&&ain!=null&&((aout.getAddress()==2&&ain.getAddress()==0x81)||(aout.getAddress()==4&&ain.getAddress()==0x85))){matches++;f=x;out=aout;}}
                    if(matches!=1)throw new IOException("既知のHIDペアを一意に検出できません");c=manager.openDevice(d);if(c==null)throw new IOException("open失敗");claimed=c.claimInterface(f,false)||c.claimInterface(f,true);if(!claimed)throw new IOException("claim失敗");
                    byte[] req=new byte[64];req[0]=0x66;req[1]=0x66;
                    try{int n=interrupt(c,out,req,true,1500);note("DFU移行要求 TX="+n);}catch(Exception e){note("移行中のUSB切断/応答不明: "+e.getMessage());}
                }catch(Exception e){note("DFU移行失敗: "+e.getMessage());}finally{if(c!=null){if(claimed)try{c.releaseInterface(f);}catch(Exception ignored){}c.close();}}
                long end=SystemClock.elapsedRealtime()+12000;while(SystemClock.elapsedRealtime()<end&&findUnique(DFU_PID)==null)SystemClock.sleep(250);
                if(findUnique(DFU_PID)!=null){note("AF51を検出。手順3で再許可してください。");updateProgress("DFU検出 / 未書き込み");}else{note("AF51未検出。再検出してください。自動再送
