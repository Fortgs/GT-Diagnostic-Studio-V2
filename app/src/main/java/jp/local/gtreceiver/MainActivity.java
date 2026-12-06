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
    private Button start, stop, scan, grant, save, resync, lutQuick;
    private UsbDevice device;
    private volatile boolean running=false, busy=false, destroyed=false;
    private volatile File latest;
    private volatile long epoch;
    private int lines=0;
    private CaptureTools capture;
    private volatile String measureContext="";
    private volatile String lastTransfer="unknown (no FW readback)";
    private boolean usbBusy(){return busy;}
    private String captureFwInfo(){FirmwarePackage p=fwPackage;return "selected_package="+(p==null?"none":p.sourceHash+" / FW="+p.firmwareHash+" / OSD="+p.osdHash)+"\nlast_transfer="+lastTransfer+"\nactual_installed_fw=unverified";}
    void refreshCaptureControls(){if(!destroyed)controls();}
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c, Intent i){
            if(PERMISSION.equals(i.getAction())) { note(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false)?"USB許可済み。診断またはDFU接続先確認へ進んでください。":"USB許可が得られませんでした。"); refresh(); }
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b); if(b!=null)lastTransfer=b.getString("lastTransfer",lastTransfer); manager=(UsbManager)getSystemService(USB_SERVICE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        IntentFilter f=new IntentFilter(PERMISSION);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,f);
        ScrollView sc=new ScrollView(this); LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(24,32,24,32);sc.addView(root);setContentView(sc);
        addText(root,"GT Diagnostic Studio V3.5.0 (Border Studio)",24);
        addText(root,"通常診断・ページ2・固定LUT 8個の一括読み出し。LUTは対応する診断FWのみ。装着せず計測してください。",15);
        status=addText(root,"未接続",16);
        scan=button(root,"USB再検出",this::refresh); grant=button(root,"USBアクセスを許可",this::permission);
        force=new CheckBox(this);force.setText("診断用IFの強制claimを許可（通常claim失敗時のみ）");root.addView(force);force.setOnCheckedChangeListener((buttonView,checked)->controls());
        pages=new Spinner(this);pages.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"全項目（2ページ交互）","入力・状態（ページ0）","分割・変換・DP情報（ページ1）","描画設定（ページ2・実験・1回のみ）","LUT一括取得（対応診断FW・195ページ）"}));root.addView(pages);
        start=button(root,"一括計測開始（100ms間隔目標・10秒）",this::start);lutQuick=button(root,"LUT全取得（確認後に開始）",()->{pages.setSelection(4);start();});stop=button(root,"停止",()->{running=false;note("停止要求");});
        values=addText(root,"ページ0: -- / ページ1: --",20);
        save=button(root,"CSVを保存",this::export);
        button(root,"画面ログをコピー",()->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("GT diagnostic",log.getText()));Toast.makeText(this,"コピーしました",Toast.LENGTH_SHORT).show();});
        resync=button(root,"映像再同期（実験・1回のみ）",this::confirmResync);
        addText(root,"ちらつき発生時だけ使用。FW書き込みなし。診断で状態0を確認できた場合のみ既存の再初期化コマンドを1回送信します。",14);
        capture=new CaptureTools(this,this::usbBusy,this::captureFwInfo,()->log.getText().toString(),this::note,b);capture.attachQuick(root);addUpdater(root);capture.attach(root);log=addText(root,"",13);log.setTextIsSelectable(true);refresh();
    }
    private TextView addText(LinearLayout r,String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setPadding(0,8,0,8);r.addView(t);return t;}
    private Button button(LinearLayout r,String s,Runnable action){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setOnClickListener(v->action.run());r.addView(b);return b;}
    private void note(String s){runOnUiThread(()->{if(destroyed)return;if(++lines>150){log.setText("");lines=1;}log.append(s+"\n");});}
    private void controls(){if(destroyed)return;if(capture!=null&&capture.isBusy()){scan.setEnabled(false);grant.setEnabled(false);force.setEnabled(false);pages.setEnabled(false);start.setEnabled(false);lutQuick.setEnabled(false);stop.setEnabled(false);save.setEnabled(false);resync.setEnabled(false);fwPick.setEnabled(false);fwEnter.setEnabled(false);fwProbe.setEnabled(false);fwFlash.setEnabled(false);capture.controls();return;}scan.setEnabled(!busy);grant.setEnabled(!busy&&device!=null);force.setEnabled(!busy);pages.setEnabled(!busy);start.setEnabled(!busy&&device!=null&&manager.hasPermission(device));lutQuick.setEnabled(start.isEnabled());stop.setEnabled(busy&&running);save.setEnabled(!busy&&latest!=null);if(resync!=null)resync.setEnabled(!busy&&device!=null&&manager.hasPermission(device)&&force.isChecked());fwControls();if(capture!=null)capture.controls();}
    private void refresh(){if(busy||destroyed)return;device=null;int count=0;for(UsbDevice d:manager.getDeviceList().values()){note(String.format(Locale.US,"USB %04x:%04x IF数=%d",d.getVendorId(),d.getProductId(),d.getInterfaceCount()));if(d.getVendorId()==0x3941&&d.getProductId()==0xaf50)note(describe(d));if(d.getVendorId()==0x3941&&d.getProductId()==0xaf50){device=d;count++;}}if(count!=1)device=null;dfuDevice=findUnique(DFU_PID);if(device!=null&&dfuDevice!=null){device=null;dfuDevice=null;}if(dfuDevice==null||approvedProbe!=null&&!approvedProbe.startsWith(dfuDevice.getDeviceName()+"|"))approvedProbe=null;status.setText(dfuDevice!=null?("GT DFU (AF51) / USB許可="+manager.hasPermission(dfuDevice)):(device==null?"GT通常モード(3941:AF50)を1台接続してください":("GT検出 / USB許可="+manager.hasPermission(device))));controls();}
    private void permission(){if(device==null||busy)return;if(manager.hasPermission(device)){refresh();return;}Intent i=new Intent(PERMISSION).setPackage(getPackageName());int flags=PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0);manager.requestPermission(device,PendingIntent.getBroadcast(this,0,i,flags));}
    private void start(){if(busy||device==null||!manager.hasPermission(device))return;int selection=pages.getSelectedItemPosition();if(selection==4){new AlertDialog.Builder(this).setTitle("固定LUT一括読み出し").setMessage("V3B系・H19〜H26など、同じ診断プロトコル対応FWを書き込み済みの場合のみ。装着せず、倍率85%で画面を固定してください。約20〜40秒。ページ0〜2と固定RAMの8テーブルを取得します。映像停止やUSB切断時は停止してください。レジスタへの書き込みは行いません。").setNegativeButton("中止",null).setPositiveButton("開始",(dialog,which)->beginMeasure(4)).show();return;}if(selection==3){new AlertDialog.Builder(this).setTitle("ページ2の実験読み出し（1回）").setMessage("ページ2対応の診断FWを書き込み済みの場合のみ実施。グラスを外してください。レジスタの読み出し可否・副作用は未確認です。映像停止やUSB切断が起きたら再送せずケーブルを抜き差しし、通常モード復帰を確認してください。").setNegativeButton("中止",null).setPositiveButton("1回だけ読み出す",(dialog,which)->beginMeasure(3)).show();return;}beginMeasure(selection);}
    private void beginMeasure(int selection){if(busy||device==null||!manager.hasPermission(device)||destroyed)return;UsbDevice d=device;boolean allowForce=force.isChecked();measureContext=capture==null?"":capture.measurementContext();busy=true;running=true;values.setText("計測開始…");controls();worker.execute(()->measure(d,allowForce,selection));}
    private void measure(UsbDevice d,boolean allowForce,int selection){
        UsbDeviceConnection conn=null;UsbInterface intf=null;boolean claimed=false;
        int ok=0,errors=0,p0=0,p1=0,p2=0,pLut=0,nextPage=0,staleCount=0;long seq=0;epoch=SystemClock.elapsedRealtime();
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
            while(running&&SystemClock.elapsedRealtime()-epoch<(selection==4?60000:10000)&&(selection!=3||seq==0)&&(selection!=4||nextPage<195)){
                long tick=SystemClock.elapsedRealtime();seq++;int page=selection==4?nextPage:selection==0?(int)((seq-1)%2):selection-1;
                byte[] req=Packet.request();if(page>=1){req[4]=0x47;req[5]=(byte)page;}byte[] response=new byte[64];int tx,rx=-1;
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
                // Consume recognized queued IN reports; never resend OUT for this page.
                if(selection==4 && tx==64){
                    int discarded=0;
                    while(running && discarded<4 && staleLutReply(response,rx,page)){
                        discarded++;staleCount++;
                        writeRow(w,SystemClock.elapsedRealtime()-epoch,seq,"STALE_RX",tx,rx,page,response,false);w.flush();
                        note("#"+seq+" 古い応答を破棄: page="+page+" marker="+(response[63]&255)+" / INのみ追加受信");
                        response=new byte[64];rx=-1;
                        try{rx=useHid?interrupt(conn,in,response,false,500):conn.bulkTransfer(in,response,64,500);}
                        catch(Exception ex){
                            errors++;writeRow(w,SystemClock.elapsedRealtime()-epoch,seq,"LUT_IN_EXCEPTION",tx,rx,page,response,false);w.flush();
                            note("追加IN失敗: "+ex.getMessage()+" / 再送せず停止");running=false;break;
                        }
                    }
                    if(!running)break;
                }
                long ms=SystemClock.elapsedRealtime()-epoch;
                boolean signature=Packet.valid(response,rx);int marker=rx==64?(response[63]&255):-1;
                if(tx==64&&signature&&(selection==4?marker==9+page:(marker==9||marker==10||marker==11)&&(selection==0?(marker==9||marker==10):marker==9+page))){
                    int actualPage=marker-9;
                    ok++;consecutive=0;if(actualPage==0)p0++;else if(actualPage==1)p1++;else if(actualPage==2)p2++;else pLut++;if(selection==4)nextPage++;
                    writeRow(w,ms,seq,actualPage==page?"OK":"OK_OTHER_PAGE",tx,rx,page,response,true);
                    final String msg=selection==4?String.format(Locale.US,"LUT一括取得: %d / 195ページ\nテーブルページ: %d / 192\n経過: %d ms",nextPage,pLut,ms):actualPage==2?geometryValues(response):String.format(Locale.US,"ページ0: %d件 / ページ1: %d件\n最新ページ: %d / marker: %d\nw10: %d / w11: %d\n経過: %d ms",p0,p1,actualPage,marker,Packet.u32(response,52),Packet.u32(response,56),ms);
                    runOnUiThread(()->{if(!destroyed)values.setText(msg);});
                }else{errors++;consecutive++;String reason=tx!=64?"TX_ERROR":rx<0?"RX_TIMEOUT":rx!=64?"RX_LENGTH":!signature?"BAD_SIGNATURE":"PAGE_MISMATCH";
                    writeRow(w,ms,seq,reason,tx,rx,page,response,false);note("#"+seq+" "+reason+" page="+page+" marker="+marker+" TX="+tx+" RX="+rx);if(selection==4){note("一括取得中の応答異常。再送せず停止。途中のCSVを保存します。");running=false;}else if(consecutive>=3){note("連続3回失敗したため停止。ファームウェアの版も確認してください。");running=false;}}
                w.flush();long delay=100-(SystemClock.elapsedRealtime()-tick);if(delay>0&&running)SystemClock.sleep(delay);
            }
        }catch(Exception e){errors++;String detail="ERROR: "+e.getMessage();note(detail);try(BufferedWriter ew=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file,true),StandardCharsets.UTF_8))){ew.write(String.format(Locale.US,"%d,%d,\"%s\"",SystemClock.elapsedRealtime()-epoch,seq,detail.replace("\"","\"\"").replace("\n"," | ").replace("\r","")));for(int j=0;j<17;j++)ew.write(",");ew.newLine();}catch(IOException ignored){note("CSVエラー追記失敗");}}finally{if(conn!=null){try{if(claimed)conn.releaseInterface(intf);}finally{conn.close();}}if(capture!=null)capture.recordCsv(file,measureContext+"\nmeasurement_file="+file.getName()+"\nmeasurement_mode="+(selection==4?"LUT_SWEEP_3B":"NORMAL")+"\ncompleted_lut_pages="+pLut+"\nstale_rx_count="+staleCount+"\nlut_rx_fix=3.4.1\napp_version=3.5.0\n");running=false;busy=false;note("終了: 有効応答="+ok+" ページ0="+p0+" ページ1="+p1+" ページ2="+p2+" LUT="+pLut+" 古い応答="+staleCount+" エラー="+errors+"。CSVを保存してください。");runOnUiThread(()->{if(!destroyed){status.setText("計測終了");controls();}});}
    }
    private static boolean staleLutReply(byte[] r,int n,int page){
        if(n!=64)return false;
        int marker=r[63]&255;
        if(Packet.valid(r,n)){
            // At startup a diagnostic page from an earlier run may be queued.
            return marker>=9 && marker<=203 && marker!=9+page && (page==0 || marker<9+page);
        }
        // Recognize the specific pre-diagnostic report seen at startup in the supplied log.
        return page==0 && (r[0]&255)==0x99 && (r[1]&255)==0xc8 && r[2]==0x40 && r[3]==0
                && r[60]==0 && r[61]==0 && r[62]==0 && r[63]==0;
    }
    private static String geometryValues(byte[] r){
        String[] h23={"42E0018C","42F0018C","42600148","42700148","42E00104","42F00104","42600104","42700104","42600018","42700018","43205210","8000EA28"};
        String[] h26={"42110014","42120014","42110084","42120084","42E00104","42F00104","42600104","42700104","4211000C","4212000C","43205210","8000EA28"};
        StringBuilder b=new StringBuilder("ページ2 / marker 11（生値・FW依存）\nH23/H26のアドレス候補。他のFWはw番号で参照。\n");
        for(int i=0;i<12;i++)b.append(String.format(Locale.US,"w%d [%s%s] = 0x%08X (%d)\n",i,h23[i],h23[i].equals(h26[i])?"":" / H26:"+h26[i],Packet.u32(r,12+i*4),Packet.u32(r,12+i*4)));return b.toString();
    }
    // Existing GT 20261102 USB command 66 A2 01, verified against original and Studio V1.
    // No DFU, no direct MMIO writes, no automatic resend. Only the known Pixel HID pair.
    private void confirmResync(){
        if(busy||device==null||!manager.hasPermission(device)||!force.isChecked())return;
        final UsbDevice target=device;
        new AlertDialog.Builder(this).setTitle("映像再同期（実験）")
            .setMessage("グラスを外してから実行してください。2560×720のちらつき中のみ使用します。映像が一時消失する可能性があります。DFU書き込みはしません。改善しない場合はケーブルを抜き差ししてください。")
            .setNegativeButton("中止",null).setPositiveButton("1回試す",(dialog,which)->{
                if(busy||destroyed||!force.isChecked()||!manager.hasPermission(target))return;
                busy=true;running=true;values.setText("再同期前の状態を確認中…");controls();
                worker.execute(()->manualResync(target));
            }).show();
    }
    private void manualResync(UsbDevice target){
        UsbDeviceConnection c=null;UsbInterface f=null;boolean claimed=false,attempted=false;
        try{
            UsbDevice d=findUnique(NORMAL_PID);
            if(d==null||findUnique(DFU_PID)!=null||!d.getDeviceName().equals(target.getDeviceName())||!manager.hasPermission(d))throw new IOException("USB接続が変化しました");
            UsbEndpoint in=null,out=null;int matches=0;
            for(int i=0;i<d.getInterfaceCount();i++){
                UsbInterface x=d.getInterface(i);
                if(x.getId()!=0||x.getAlternateSetting()!=0||x.getInterfaceClass()!=3||x.getInterfaceSubclass()!=0||x.getInterfaceProtocol()!=0)continue;
                UsbEndpoint a=null,b=null;
                for(int j=0;j<x.getEndpointCount();j++){
                    UsbEndpoint e=x.getEndpoint(j);
                    if(e.getType()!=UsbConstants.USB_ENDPOINT_XFER_INT||e.getMaxPacketSize()!=64)continue;
                    if(e.getAddress()==0x81)a=e;if(e.getAddress()==0x02)b=e;
                }
                if(a!=null&&b!=null){matches++;f=x;in=a;out=b;}
            }
            if(matches!=1)throw new IOException("Pixel用のHID IF0 / 02・81を一意に特定できません");
            c=manager.openDevice(d);if(c==null)throw new IOException("USB open失敗");
            claimed=c.claimInterface(f,false)||c.claimInterface(f,true);if(!claimed)throw new IOException("HID claim失敗");
            int valid=0,zero=0,normal=0,other=0;
            for(int i=0;i<12&&running;i++){
                byte[] response=new byte[64];
                if(interrupt(c,out,Packet.request(),true,300)!=64)throw new IOException("事前診断TX失敗");
                int rx=interrupt(c,in,response,false,500);
                if(Packet.valid(response,rx)&&(response[63]&255)==9){
                    long clock=Packet.u32(response,12),total=Packet.u32(response,20),active=Packet.u32(response,28),mode=Packet.u32(response,48)&255;
                    if(clock!=122400L||total!=0x02ee0aa0L||active!=0x02d00a00L||mode!=2)throw new IOException("想定した2560×720 / Studio V1の状態ではありません");
                    long e=Packet.u32(response,52),g=Packet.u32(response,56);valid++;
                    if(e==0&&g==0)zero++;else if(e==90&&g==90)normal++;else other++;
                }
                if(running)SystemClock.sleep(130);
            }
            note("再同期前: 有効="+valid+" 両方0="+zero+" 両方90="+normal+" その他="+other);
            if(!running||destroyed)throw new IOException("中止要求");
            if(valid<6||zero<2||other!=0)throw new IOException("再同期条件を満たしません（有効6件以上、両方0が2件以上、その他0件）");
            UsbDevice current=findUnique(NORMAL_PID);
            if(current==null||!current.getDeviceName().equals(d.getDeviceName())||findUnique(DFU_PID)!=null)throw new IOException("送信直前に接続が変化しました");
            byte[] cmd=new byte[64];cmd[0]=0x66;cmd[1]=(byte)0xa2;cmd[2]=1;
            attempted=true;
            int tx=interrupt(c,out,cmd,true,1500);
            note("再同期要求 66 A2 01: TX="+tx+"/64（実行結果未確認、自動再送なし）");
            if(tx!=64)throw new IOException("再同期送信結果不明");
            runOnUiThread(()->{if(!destroyed)values.setText("再同期要求を1回送信しました。映像復帰を確認してください。実行結果は未確認です。");});
        }catch(Exception e){note((attempted?"再同期結果不明：自動再送なし":"再同期未送信")+" / "+e.getMessage());}
        finally{
            if(c!=null){try{if(claimed)c.releaseInterface(f);}catch(Exception ignored){}finally{c.close();}}
            if(attempted){note("再初期化待ち（8秒間は追加送信なし）");SystemClock.sleep(8000);note("映像を確認し、10秒診断を実施してください。改善しない場合はケーブルを抜き差ししてください。");}
            running=false;finishTask();
        }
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
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(capture!=null&&capture.onResult(request,result,data))return;if(request==PICK_FW){if(result==RESULT_OK&&data!=null&&data.getData()!=null)loadFirmware(new UriHolder(data.getData()));return;}if(request!=EXPORT||result!=RESULT_OK||data==null||data.getData()==null||latest==null)return;try(InputStream in=new FileInputStream(latest);OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out==null)throw new IOException("保存先を開けません");byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);note("CSV保存完了");}catch(Exception e){note("保存失敗: "+e.getMessage());}}
    @Override protected void onResume(){super.onResume();if(capture!=null&&!capture.isBusy())capture.refresh();}
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);if(capture!=null)capture.saveState(b);b.putString("lastTransfer",lastTransfer);}
    @Override protected void onStop(){running=false;super.onStop();}
    @Override protected void onDestroy(){destroyed=true;running=false;if(capture!=null)capture.close();unregisterReceiver(receiver);worker.shutdown();super.onDestroy();}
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
                if(findUnique(DFU_PID)!=null){note("AF51を検出。手順3で再許可してください。");updateProgress("DFU検出 / 未書き込み");}else{note("AF51未検出。再検出してください。自動再送はしません。");updateProgress("DFU移行未確認");}finishTask();
            });
        }).show();
    }
    private void probeDfu(){
        if(busy||dfuDevice==null)return;UsbDevice d=dfuDevice;
        if(!manager.hasPermission(d)){requestDfuPermission(d);note("DFUのUSBアクセスを許可後、手順3を再度押してください。");return;}
        approvedProbe=null;busy=true;controls();worker.execute(()->{
            UsbDeviceConnection c=null;try{c=openDfu(d);
                DfuTargets t=discoverDfu(d,c);note(t.description());
                // Select each named alternate and verify GETSTATE, without DNLOAD/GETSTATUS.
                if(!c.claimInterface(t.firmware,false))throw new IOException("DFU claim失敗");
                try{for(UsbInterface target:new UsbInterface[]{t.osd,t.firmware}){
                    if(!c.setInterface(target))throw new IOException("DFU alternate選択失敗: "+target.getAlternateSetting());
                    byte[] b=new byte[1];int n=c.controlTransfer(0xa1,5,0,target.getId(),b,1,1500);if(n!=1)throw new IOException("DFU GETSTATE失敗: "+n);
                    int state=b[0]&255;note("alt="+target.getAlternateSetting()+" GETSTATE="+state+" / 書き込みなし");if(state!=2&&state!=5&&state!=9&&state!=10)throw new IOException("待機状態ではありません。PCで復旧してください: "+state);
                }}finally{c.releaseInterface(t.firmware);}
                approvedProbe=t.key(d);updateProgress("DFU接続先確認済み（未書き込み）");
            }catch(Exception e){note("DFU接続確認失敗: "+e.getMessage());updateProgress("DFU接続確認失敗");}finally{if(c!=null)c.close();finishTask();}
        });
    }
    private UsbDeviceConnection openDfu(UsbDevice d)throws IOException{
        UsbDevice now=findUnique(DFU_PID);if(findUnique(NORMAL_PID)!=null||now==null||!now.getDeviceName().equals(d.getDeviceName())||!manager.hasPermission(d))throw new IOException("AF51接続/許可が変化しました");UsbDeviceConnection c=manager.openDevice(d);if(c==null)throw new IOException("DFU open失敗");return c;
    }
    private static class DfuTargets{
        UsbInterface firmware,osd;String firmwareName,osdName;int xfer;
        String description(){return "DFU確認: OSD IF="+osd.getId()+" alt="+osd.getAlternateSetting()+" name="+osdName+" / FW IF="+firmware.getId()+" alt="+firmware.getAlternateSetting()+" name="+firmwareName+" / transfer="+xfer;}
        String key(UsbDevice d){return d.getDeviceName()+"|"+description();}
    }
    private static int u16(byte[] b,int p){return (b[p]&255)|((b[p+1]&255)<<8);}
    private static byte[] getDescriptor(UsbDeviceConnection c,int type,int idx,int lang,int length)throws IOException{byte[] buf=new byte[length];int n=c.controlTransfer(0x80,6,(type<<8)|idx,lang,buf,length,2000);if(n<2||n>length)throw new IOException("GET_DESCRIPTOR失敗 type="+type+" index="+idx+" n="+n);return java.util.Arrays.copyOf(buf,n);}
    private static String getString(UsbDeviceConnection c,int index)throws IOException{if(index==0)return "";byte[] langs=getDescriptor(c,3,0,0,255);if(langs.length<4||langs[1]!=3)throw new IOException("USB言語記述子異常");byte[] b=getDescriptor(c,3,index,u16(langs,2),255);int n=b[0]&255;if(b[1]!=3||n<2||n>b.length||(n&1)!=0)throw new IOException("USB文字列記述子異常");return new String(b,2,n-2,java.nio.charset.StandardCharsets.UTF_16LE);}
    private DfuTargets discoverDfu(UsbDevice d,UsbDeviceConnection c)throws IOException{
        if(d.getConfigurationCount()!=1||d.getConfiguration(0).getId()!=1)throw new IOException("想定外のUSB configuration");
        byte[] hdr=getDescriptor(c,2,0,0,9);if(hdr.length!=9||hdr[1]!=2)throw new IOException("構成記述子異常");int length=u16(hdr,2);if(length<9||length>16384)throw new IOException("構成記述子長異常");byte[] desc=getDescriptor(c,2,0,0,length);if(desc.length!=length)throw new IOException("構成記述子が不足");
        java.util.Map<String,Integer> names=new java.util.HashMap<>();int xfer=0;boolean isDfu=false;
        for(int p=0;p+2<=desc.length;){int len=desc[p]&255,type=desc[p+1]&255;if(len<2||p+len>desc.length)throw new IOException("壊れたUSB記述子");if(type==4&&len>=9){isDfu=(desc[p+5]&255)==0xfe&&(desc[p+6]&255)==1&&(desc[p+7]&255)==2;if(isDfu)names.put((desc[p+2]&255)+":"+(desc[p+3]&255),desc[p+8]&255);}
            if(type==0x21&&len>=9&&isDfu){int flags=desc[p+2]&255,size=u16(desc,p+5),ver=u16(desc,p+7);note(String.format(Locale.US,"DFU descriptor flags=%02x transfer=%d version=%04x",flags,size,ver));if((flags&1)==0||size!=1024||ver==0x011a)throw new IOException("対象外のDFU方式");if(xfer!=0&&xfer!=size)throw new IOException("DFU転送長不一致");xfer=size;}p+=len;}
        if(xfer!=1024)throw new IOException("DFU転送長を確認できません");DfuTargets t=new DfuTargets();t.xfer=xfer;
        for(int i=0;i<d.getInterfaceCount();i++){UsbInterface f=d.getInterface(i);if(f.getInterfaceClass()!=0xfe||f.getInterfaceSubclass()!=1||f.getInterfaceProtocol()!=2)continue;String name=f.getName();Integer idx=names.get(f.getId()+":"+f.getAlternateSetting());if(idx==null)throw new IOException("IF記述子不一致");if(name==null||name.trim().isEmpty())name=getString(c,idx);String lower=name.toLowerCase(Locale.ROOT);note("DFU IF="+f.getId()+" alt="+f.getAlternateSetting()+" name="+name);if(lower.contains("osd_images")){if(t.osd!=null)throw new IOException("OSD先が複数");t.osd=f;t.osdName=name;}else if(lower.contains("firmware")){if(t.firmware!=null)throw new IOException("FW先が複数");t.firmware=f;t.firmwareName=name;}}
        if(t.osd==null||t.firmware==null||t.osd.getId()!=0||t.firmware.getId()!=0||t.osd.getAlternateSetting()==t.firmware.getAlternateSetting())throw new IOException("IF0のOSD/FWを名前で一意に確認できません。推測で書き込みません。");return t;
    }
    private void confirmFlash(){
        if(busy||fwPackage==null||dfuDevice==null||approvedProbe==null||!manager.hasPermission(dfuDevice))return;
        final FirmwarePackage p=fwPackage;final UsbDevice d=dfuDevice;final String approval=approvedProbe;
        new AlertDialog.Builder(this).setTitle("実験的ファームウェア書き込み").setMessage(p.description()+"\n\nOSD → firmware の順に書き込みます。電源断・アプリ終了・抜き差し禁止。書き込み後の読み戻し検証はできません。失敗時はPC公式サイトで復旧が必要です。開始しますか？").setNegativeButton("中止",null).setPositiveButton("書き込み開始",(a,b)->{if(busy)return;busy=true;flashActive=true;approvedProbe=null;controls();worker.execute(()->flash(d,p,approval));}).show();
    }
    private void flash(UsbDevice d,FirmwarePackage p,String approval){
        try{
            DfuTargets t;UsbDeviceConnection c=openDfu(d);try{t=discoverDfu(d,c);if(!t.key(d).equals(approval))throw new IOException("接続先が事前確認と一致しません");}finally{c.close();}
            lastTransfer="attempted / actual installed FW unknown: "+p.sourceHash+" / FW="+p.firmwareHash;note("書き込み開始: "+p.sourceHash);long all=(long)p.osd.length+p.firmware.length;
            transferPart(d,t.osd,p.osd,"OSD",0,all,false,t.xfer);
            SystemClock.sleep(200); // official updater closes/reopens the session between alternate settings
            UsbDevice next=findUnique(DFU_PID);if(next==null||!next.getDeviceName().equals(d.getDeviceName()))throw new IOException("OSD後のDFU接続変化。自動続行しません。");
            DfuTargets t2;c=openDfu(next);try{t2=discoverDfu(next,c);if(!t2.key(next).equals(approval))throw new IOException("OSD後に転送先が変化");}finally{c.close();}
            boolean confirmed=transferPart(next,t2.firmware,p.firmware,"FW",p.osd.length,all,true,t2.xfer);
            lastTransfer="all blocks sent; readback unverified: "+p.sourceHash+" / FW="+p.firmwareHash+" / time_ms="+System.currentTimeMillis();
            if(confirmed){note("DFU転送・最終ステータス正常。読み戻し未検証。再接続して表示を確認してください。");updateProgress("転送完了 / 実機起動未確認");}
            else{note("全ブロック送信後にDFU離脱/リセット要求。最終反映は未確認。通常モードと映像を確認してください。");updateProgress("転送済み / 最終反映未確認");}
        }catch(Exception e){note("更新停止: "+e.getMessage()+"。自動再試行しません。公式PC復旧手順を使用してください。");updateProgress("更新停止 / 復旧要確認");}finally{finishTask();}
    }
    private static class DfuStatus{final int status,delay,state;DfuStatus(byte[] b){status=b[0]&255;delay=(b[1]&255)|((b[2]&255)<<8)|((b[3]&255)<<16);state=b[4]&255;}}
    private static DfuStatus dfuStatus(UsbDeviceConnection c,int id)throws IOException{byte[] b=new byte[6];int n=c.controlTransfer(0xa1,3,0,id,b,6,5000);if(n!=6)throw new IOException("GETSTATUS失敗: "+n);return new DfuStatus(b);}
    private static void dfuOut(UsbDeviceConnection c,int id,int request,int block,byte[] b)throws IOException{int n=c.controlTransfer(0x21,request,block,id,b,b.length,10000);if(n!=b.length)throw new IOException("DFU OUT不一致 req="+request+" block="+block+" expected="+b.length+" actual="+n);}
    private static void prepareDfu(UsbDeviceConnection c,int id)throws IOException{
        byte[] b=new byte[1];int n=c.controlTransfer(0xa1,5,0,id,b,1,2000);if(n!=1)throw new IOException("GETSTATE失敗");int s=b[0]&255;
        if(s==10)dfuOut(c,id,4,0,new byte[0]);else if(s==5||s==9)dfuOut(c,id,6,0,new byte[0]);else if(s!=2)throw new IOException("書き込み前のDFU state不正: "+s);
        DfuStatus st=dfuStatus(c,id);if(st.status!=0||st.state!=2)throw new IOException("DFU IDLE未確認 status="+st.status+" state="+st.state);
    }
    private static DfuStatus waitDfu(UsbDeviceConnection c,int id,boolean manifest)throws IOException{
        long end=SystemClock.elapsedRealtime()+(manifest?180000:60000);while(SystemClock.elapsedRealtime()<end){DfuStatus st=dfuStatus(c,id);if(st.status!=0||st.state==10)throw new IOException("DFUエラー status="+st.status+" state="+st.state);
            if(manifest?(st.state==2||st.state==8):st.state==5)return st;
            if(manifest?(st.state!=6&&st.state!=7):(st.state!=3&&st.state!=4))throw new IOException("予期しないDFU state="+st.state);
            if(st.delay>60000||SystemClock.elapsedRealtime()+st.delay>end)throw new IOException("DFU待機時間超過");SystemClock.sleep(Math.max(1,st.delay));}
        throw new IOException("DFU状態待ちタイムアウト");
    }
    private boolean transferPart(UsbDevice d,UsbInterface f,byte[] data,String name,long base,long total,boolean last,int xfer)throws IOException{
        UsbDeviceConnection c=openDfu(d);try{
            if(!c.claimInterface(f,false))throw new IOException(name+" DFU claim失敗");
            try{if(!c.setInterface(f))throw new IOException(name+" alternate選択失敗");int id=f.getId();prepareDfu(c,id);note(name+" 書き込み開始 / alt="+f.getAlternateSetting()+" / bytes="+data.length);int block=0,prev=-1;
                for(int offset=0;offset<data.length;){int size=Math.min(xfer,data.length-offset);byte[] chunk=java.util.Arrays.copyOfRange(data,offset,offset+size);dfuOut(c,id,1,block,chunk);waitDfu(c,id,false);offset+=size;block++;int percent=(int)((base+offset)*99/total);if(percent!=prev){prev=percent;updateProgress(name+" 転送 "+percent+"% / block "+block);}}
                updateProgress(name+" 最終反映中（抜かないでください）");dfuOut(c,id,1,block,new byte[0]);
                // Only a completed final empty OUT allows a possible manifestation disconnect.
                try{DfuStatus st=waitDfu(c,id,true);note(name+" manifest state="+st.state);if(st.state==2)return true;if(last&&st.state==8)return false;throw new IOException(name+" 次の転送に進めない状態="+st.state);}
                catch(IOException e){if(last&&findUnique(DFU_PID)==null&&findUnique(NORMAL_PID)!=null&&e.getMessage().startsWith("GETSTATUS失敗")){note("最終GETSTATUS中に通常モードへ再認識");return false;}throw e;}
            }finally{try{c.releaseInterface(f);}catch(Exception ignored){}}
        }finally{c.close();}
    }
    @Override public void onBackPressed(){if(flashActive){Toast.makeText(this,"更新中は戻れません",Toast.LENGTH_SHORT).show();return;}super.onBackPressed();}

    private static final class FirmwarePackage {
        static final String FW="gemini_firmware_20261102_195511.dfu", OSD="gemini_osd_images_20261102_195511.dfu";
        static final int FW_LEN=1289224, OSD_LEN=10617312;
        static final String PURE_FW="7d70fbf9043efc9096535b3cbaf243d69aad42f2218fca9608351c507c6e8f51", PURE_OSD="e46f1166d152e715e7e5b2c4186c7cfef02df672c2e6eaef97292555a9d0a344";
        final byte[] firmware,osd;final String sourceHash,firmwareHash,osdHash;
        FirmwarePackage(byte[] f,byte[] o,String hash)throws IOException{validate(f,FW_LEN,true);validate(o,OSD_LEN,false);firmware=f;osd=o;sourceHash=hash;firmwareHash=sha(f);osdHash=sha(o);}
        String description(){return (firmwareHash.equals(PURE_FW)&&osdHash.equals(PURE_OSD)?"純正20261102と一致":"実験用20261102系（署名未確認）")+"\nCRC確認済み / ZIP SHA256: "+sourceHash+"\nFW SHA256: "+firmwareHash+"\nOSD SHA256: "+osdHash;}
        static byte[] readLimited(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1){if(n==0)continue;if((long)out.size()+n>max)throw new IOException("ファイルサイズ上限超過");out.write(b,0,n);}return out.toByteArray();}
        static String sha(byte[] data)throws IOException{try{byte[] b=java.security.MessageDigest.getInstance("SHA-256").digest(data);StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.US,"%02x",x&255));return s.toString();}catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}}
        static FirmwarePackage parse(byte[] zip)throws IOException{return parseZip(zip,sha(zip),0);}
        static FirmwarePackage parseZip(byte[] zip,String hash,int level)throws IOException{
            if(zip.length<4||zip[0]!=0x50||zip[1]!=0x4b||zip[2]!=3||zip[3]!=4)throw new IOException("ZIP形式ではありません");
            byte[] f=null,o=null,inner=null;int entries=0;long expanded=0;
            try(java.util.zip.ZipInputStream z=new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip))){java.util.zip.ZipEntry e;while((e=z.getNextEntry())!=null){if(++entries>128)throw new IOException("ZIPエントリ過多");if(e.isDirectory()){z.closeEntry();continue;}String n=e.getName();String lower=n.toLowerCase(Locale.ROOT);String base=n.substring(n.lastIndexOf('/')+1);
                // Bound every entry, even ignored documentation files; never extract paths to disk.
                int max=base.equals(FW)?FW_LEN:base.equals(OSD)?OSD_LEN:lower.endsWith(".zip")?20*1024*1024:2*1024*1024;
                byte[] b=readLimited(z,max);expanded+=b.length;if(expanded>32*1024*1024)throw new IOException("ZIP展開上限超過");z.closeEntry();
                if(base.equals(FW)){if(f!=null)throw new IOException("FW重複");f=b;}else if(base.equals(OSD)){if(o!=null)throw new IOException("OSD重複");o=b;}else if(lower.endsWith(".dfu"))throw new IOException("対象外DFU: "+n);else if(lower.endsWith(".zip")){if(inner!=null)throw new IOException("内部ZIPが複数あります。個別の更新ZIPを選択してください");inner=b;}
            }}
            if(f!=null&&o!=null&&inner==null)return new FirmwarePackage(f,o,hash);
            if(f==null&&o==null&&inner!=null&&level==0)return parseZip(inner,hash,1);
            throw new IOException("FWとOSDのペアを一意に選べません");
        }
        static void validate(byte[] b,int expected,boolean fw)throws IOException{
            if(b.length!=expected)throw new IOException("DFU長不一致: "+b.length);byte[] suffix={0,1,0,0,0,0,0,1,0x55,0x46,0x44,0x10};for(int i=0;i<suffix.length;i++)if(b[b.length-16+i]!=suffix[i])throw new IOException("DFU suffix不一致");
            if(fw&&(b[0]!=0x4e||b[1]!=0x42||b[2]!=0||b[3]!=0))throw new IOException("FWヘッダ不一致");
            java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(b,0,b.length-4);long actual=0;for(int i=0;i<4;i++)actual|=(long)(b[b.length-4+i]&255)<<(8*i);if((crc.getValue()^0xffffffffL)!=actual)throw new IOException("DFU CRC不一致");
        }
    }

}
