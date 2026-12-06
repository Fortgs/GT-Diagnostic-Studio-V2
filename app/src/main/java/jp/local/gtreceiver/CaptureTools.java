package jp.local.gtreceiver;

import android.accessibilityservice.AccessibilityService;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.zip.*;

/** Independent visual evidence module. No USB commands and no automatic capture. */
final class CaptureTools {
    static final int CAMERA=30, IMPORT_LEFT=31, IMPORT_RIGHT=32, BUNDLE=33;
    private final Activity a;
    private final BooleanSupplier usbBusy;
    private final Supplier<String> fwInfo, log;
    private final Consumer<String> note;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ArrayList<Button> buttons=new ArrayList<>();
    private final ArrayList<Display> displays=new ArrayList<>();
    private File session;
    private Spinner selector;
    private TextView info;
    private ImageView screen,left,right;
    private boolean busy=false, closed=false;
    private String pendingPhoto, pendingSide, pendingMeta;
    private Presentation pattern;
    private String patternId = "none";
    private BorderPattern borderView;
    private LinearLayout borderPanel;
    private Spinner borderWidth,borderSides,borderMode;
    private TextView borderInfo;
    private EditText observation, testCondition;
    private final int[] widths={0,16,32,64,96,128,192,256,320};
    private final ArrayList<Spinner> patternSelectors=new ArrayList<>();
    CaptureTools(Activity a,BooleanSupplier usbBusy,Supplier<String> fwInfo,Supplier<String> log,Consumer<String> note, Bundle state){
        this.a=a;this.usbBusy=usbBusy;this.fwInfo=fwInfo;this.log=log;this.note=note;
        String sid=state==null?null:state.getString("gt_capture_session");
        if(sid==null||!sid.matches("session_[0-9]+"))sid="session_"+System.currentTimeMillis();
        session=new File(new File(a.getFilesDir(),"visual_diagnostics"),sid);session.mkdirs();
        if(state!=null){pendingPhoto=state.getString("gt_pending_photo");pendingSide=state.getString("gt_pending_side");pendingMeta=state.getString("gt_pending_meta");}
        busy=pendingPhoto!=null;
    }
    void saveState(Bundle b){b.putString("gt_capture_session",session.getName());b.putString("gt_pending_photo",pendingPhoto);b.putString("gt_pending_side",pendingSide);b.putString("gt_pending_meta",pendingMeta);}
    boolean isBusy(){return busy;}
    private boolean available(){return !busy&&!usbBusy.getAsBoolean()&&!closed;}
    void attachQuick(LinearLayout root){
        button(root,"余白診断を外部画面に表示（黒帯テスト）",this::showBorder);
        testCondition=new EditText(a);testCondition.setHint("任意：実機FW名 / 倍率 / Pinned等（手入力）");testCondition.setSingleLine(true);root.addView(testCondition);
        borderPanel=new LinearLayout(a);borderPanel.setOrientation(LinearLayout.VERTICAL);root.addView(borderPanel);borderPanel.setVisibility(View.GONE);
        borderInfo=new TextView(a);borderPanel.addView(borderInfo);
        borderWidth=choice(borderPanel,"黒帯幅（基準キャンバスpx）",new String[]{"0","16","32","64","96","128","192","256","320"});
        borderSides=choice(borderPanel,"黒帯を付ける辺",new String[]{"全辺","上下","左右","上のみ","下のみ","左のみ","右のみ"});
        borderMode=choice(borderPanel,"表示内容",new String[]{"四色の端＋格子","全面黒","全面グレー","全面白","1/2/4/8px 縞（解像度比較）"});
        button(borderPanel,"次の黒帯幅",()->borderWidth.setSelection((borderWidth.getSelectedItemPosition()+1)%widths.length));
        observation=new EditText(a);observation.setHint("観察結果（消失・減少・変化なし、左右上下など）");observation.setMinLines(2);borderPanel.addView(observation);
        button(borderPanel,"観察メモを診断セットに保存",this::saveObservation);
        button(borderPanel,"外部画面をPNG撮影",this::screenshot);
        button(borderPanel,"余白診断を閉じる",this::hidePattern);
    }
    private Spinner choice(LinearLayout root,String label,String[] options){
        TextView t=new TextView(a);t.setText(label);root.addView(t);Spinner s=new Spinner(a);s.setAdapter(new ArrayAdapter<String>(a,android.R.layout.simple_spinner_dropdown_item,options));root.addView(s);patternSelectors.add(s);
        s.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onItemSelected(android.widget.AdapterView<?> p,View v,int position,long id){updateBorder();}public void onNothingSelected(android.widget.AdapterView<?> p){}});return s;
    }
    private void showBorder(){
        refresh();Display d=selected();if(d==null){note.accept("外部画面を選択してください（複数台の場合は下の外部画面選択欄）");return;}
        hidePattern();try{
            final Presentation pr=new Presentation(a,d);pattern=pr;borderView=new BorderPattern(pr.getContext());pr.setContentView(borderView);
            pr.getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,WindowManager.LayoutParams.FLAG_FULLSCREEN);
            pr.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            pr.setOnDismissListener(dialog->{if(pattern==pr){pattern=null;patternId="none";borderView=null;borderPanel.setVisibility(View.GONE);}});
            pr.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);pr.show();borderPanel.setVisibility(View.VISIBLE);borderView.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateBorder());updateBorder();note.accept("余白診断開始：外部画面に静止パターン表示（USB/FW変更なし）");
        }catch(Exception e){hidePattern();note.accept("余白診断開始失敗: "+e.getMessage());}
    }
    private void updateBorder(){
        if(borderView==null||pattern==null||!pattern.isShowing()||borderWidth==null||borderSides==null||borderMode==null)return;
        int w=borderWidth.getSelectedItemPosition(),s=borderSides.getSelectedItemPosition(),m=borderMode.getSelectedItemPosition();if(w<0||s<0||m<0)return;
        borderView.configure(widths[w],s,m);patternId="BORDER_"+BorderPattern.MODES[m]+"_"+widths[w]+"_SIDE"+s;
        borderInfo.setText(describe(pattern.getDisplay())+"\n描画領域: "+borderView.getWidth()+"×"+borderView.getHeight()+" / 黒帯 "+widths[w]+" 基準px\n物理出力と1:1かは未確認。操作はスマホ側で行います。");
    }
    private void saveObservation(){
        if(borderView==null||pattern==null||!pattern.isShowing())return;
        try{textFile(name("observation","txt"),metadata("border_observation",pattern.getDisplay())+"observation=\n"+observation.getText()+"\n");observation.setText("");note.accept("観察メモを保存しました");}catch(Exception e){note.accept("観察メモ保存失敗: "+e.getMessage());}
    }
    void attach(LinearLayout root){
        TextView title=new TextView(a);title.setText("外部画面 / レンズ撮影 / 診断セット");title.setTextSize(21);root.addView(title);
        info=new TextView(a);root.addView(info);selector=new Spinner(a);root.addView(selector);
        button(root,"新しい診断セットを開始",this::newSession);
        button(root,"過去の診断セットを選択",this::chooseSession);
        button(root,"外部画面を再検出",this::refresh);
        button(root,"ユーザー補助サービスを設定",()->a.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button(root,"外部画面をPNGで撮影",this::screenshot);
        button(root,"座標テストパターンを外部画面に表示",this::showPattern);
        button(root,"診断A：XY座標マップ（縦横のずれ）",()->showProbe("XY_MAP"));
        button(root,"診断B：離散マーカー（折り返し・重複）",()->showProbe("SPARSE"));
        button(root,"テストパターンを閉じる",this::hidePattern);
        button(root,"左目レンズをカメラで撮影",()->camera("left"));
        button(root,"右目レンズをカメラで撮影",()->camera("right"));
        button(root,"別の端末で撮影した左目写真を追加",()->pick(IMPORT_LEFT));
        button(root,"別の端末で撮影した右目写真を追加",()->pick(IMPORT_RIGHT));
        TextView hint=new TextView(a);hint.setText("実画面はレンズ越しに撮影。グラスを外し、室内でレンズにカメラを近づけて左右別々に撮影してください。画像は端末内のみ保存。ZIPを送る前に内容を確認してください。");root.addView(hint);
        LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.HORIZONTAL);root.addView(row);screen=preview(row,"Android出力");left=preview(row,"左目");right=preview(row,"右目");
        button(root,"画像・診断CSV・ログをZIP保存",this::export);
        refresh();updatePreview();
    }
    private ImageView preview(LinearLayout row,String label){LinearLayout col=new LinearLayout(a);col.setOrientation(LinearLayout.VERTICAL);row.addView(col,new LinearLayout.LayoutParams(0,-2,1));TextView t=new TextView(a);t.setText(label);col.addView(t);ImageView iv=new ImageView(a);iv.setAdjustViewBounds(true);iv.setScaleType(ImageView.ScaleType.FIT_CENTER);col.addView(iv,new LinearLayout.LayoutParams(-1,(int)(120*a.getResources().getDisplayMetrics().density)));return iv;}
    private void button(LinearLayout root,String label,Runnable action){Button b=new Button(a);b.setText(label);b.setAllCaps(false);b.setOnClickListener(v->{if(available())action.run();});root.addView(b);buttons.add(b);}
    void controls(){for(Button b:buttons)b.setEnabled(available());for(Spinner s:patternSelectors)s.setEnabled(available());if(selector!=null)selector.setEnabled(available());if(observation!=null)observation.setEnabled(available());if(testCondition!=null)testCondition.setEnabled(available());}
    private void setBusy(boolean x){busy=x;controls();if(a instanceof MainActivity)((MainActivity)a).refreshCaptureControls();}
    void refresh(){if(closed||selector==null)return;Display old=selected();int oldId=old==null?-1:old.getDisplayId();displays.clear();ArrayList<String> labels=new ArrayList<>();labels.add("外部画面を選択");displays.add(null);DisplayManager dm=(DisplayManager)a.getSystemService(Context.DISPLAY_SERVICE);for(Display d:dm.getDisplays()){if(d.getDisplayId()==Display.DEFAULT_DISPLAY||!d.isValid())continue;displays.add(d);labels.add(describe(d));}selector.setAdapter(new ArrayAdapter<String>(a,android.R.layout.simple_spinner_dropdown_item,labels));if(displays.size()==2)selector.setSelection(1);else for(int i=1;i<displays.size();i++)if(displays.get(i).getDisplayId()==oldId)selector.setSelection(i);info.setText((displays.size()==1?"外部画面未検出":"外部画面: "+(displays.size()-1)+"台")+" / キャプチャ許可: "+(ExternalScreenshotService.active!=null?"有効":"未接続")+"\n"+session.getName());controls();}
    private static String describe(Display d){Display.Mode m=d.getMode();return String.format(Locale.US,"ID=%d %s %dx%d %.2fHz",d.getDisplayId(),d.getName(),m.getPhysicalWidth(),m.getPhysicalHeight(),m.getRefreshRate());}
    private Display selected(){if(selector==null)return null;int n=selector.getSelectedItemPosition();if(n<0||n>=displays.size())return null;Display d=displays.get(n);return d!=null&&d.isValid()&&d.getDisplayId()!=Display.DEFAULT_DISPLAY?d:null;}
    private String metadata(String type,Display d){return "type="+type+"\nwall_clock_ms="+System.currentTimeMillis()+"\niso_time="+new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX",Locale.US).format(new Date())+"\nexternal_display="+(d==null?"unknown":describe(d))+"\n"+fwInfo.get()+"\noperator_test_condition="+(testCondition==null?"":testCondition.getText().toString().replace("\n"," "))+"\n"+"active_test_pattern="+(pattern!=null&&pattern.isShowing()?patternId:"none")+"\n"+(borderView!=null&&pattern!=null&&pattern.isShowing()?borderView.details():"");}
    private void newSession(){new AlertDialog.Builder(a).setTitle("新規診断セット").setMessage("現在のセットは端末内に残り、過去のセットから再選択できます。必要なZIPは先に保存してください。新しいセットを開始しますか？").setNegativeButton("中止",null).setPositiveButton("開始",(dialog,which)->{if(!available())return;session=new File(new File(a.getFilesDir(),"visual_diagnostics"),"session_"+System.currentTimeMillis());session.mkdirs();screen.setImageDrawable(null);left.setImageDrawable(null);right.setImageDrawable(null);refresh();note.accept("新しい診断セット開始");}).show();}
    private void chooseSession(){
        File[] fs=new File(a.getFilesDir(),"visual_diagnostics").listFiles(f->f.isDirectory()&&f.getName().matches("session_[0-9]+"));
        if(fs==null||fs.length==0){note.accept("保存済みセットなし");return;}
        Arrays.sort(fs,Comparator.comparing(File::getName).reversed());String[] labels=new String[fs.length];
        for(int i=0;i<fs.length;i++){File[] entries=fs[i].listFiles();labels[i]=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US).format(new Date(Long.parseLong(fs[i].getName().substring(8))))+" / "+(entries==null?0:entries.length)+" files"+(fs[i].equals(session)?"（現在）":"");}
        new AlertDialog.Builder(a).setTitle("診断セットを選択").setItems(labels,(dialog,which)->{if(!available())return;session=fs[which];screen.setImageDrawable(null);left.setImageDrawable(null);right.setImageDrawable(null);refresh();updatePreview();note.accept("診断セット選択: "+session.getName());}).setNegativeButton("中止",null).show();
    }
    private String name(String kind,String ext){return kind+"_"+System.currentTimeMillis()+"_"+UUID.randomUUID().toString().substring(0,8)+"."+ext;}
    private void textFile(String name,String text)throws IOException{try(OutputStream out=new FileOutputStream(new File(session,name))){out.write(text.getBytes(StandardCharsets.UTF_8));}}
    private void screenshot(){Display d=pattern!=null&&pattern.isShowing()?pattern.getDisplay():selected();if(d==null){note.accept("外部ディスプレイを選択してください");return;}if(Build.VERSION.SDK_INT<30||ExternalScreenshotService.active==null){note.accept("Android 11以上・GTキャプチャサービスの許可が必要です");return;}
        final int id=d.getDisplayId();final String meta=metadata("android_external",d);final String base=name("android","png");setBusy(true);
        try{ExternalScreenshotService.active.takeScreenshot(id,io,new AccessibilityService.TakeScreenshotCallback(){
            @Override public void onSuccess(AccessibilityService.ScreenshotResult result){File file=new File(session,base);try(android.hardware.HardwareBuffer buffer=result.getHardwareBuffer()){
                Bitmap hw=Bitmap.wrapHardwareBuffer(buffer,result.getColorSpace());if(hw==null)throw new IOException("bitmap unavailable");
                Bitmap b=hw.copy(Bitmap.Config.ARGB_8888,false);hw.recycle();if(b==null)throw new IOException("bitmap copy failed");int w=b.getWidth(),h=b.getHeight();try(OutputStream out=new FileOutputStream(file)){if(!b.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("PNG保存失敗");}finally{b.recycle();}textFile(base+".txt",meta+"image_width="+w+"\nimage_height="+h+"\n");done("外部画面保存: "+w+"×"+h);}catch(Exception e){file.delete();done("外部画面保存失敗: "+e.getMessage());}}
            @Override public void onFailure(int error){done("外部画面撮影失敗 code="+error+"（保護画面・外部画面のOS制約等。内蔵画面への代替撮影はしません）");}
        });}catch(Exception e){done("外部画面撮影失敗: "+e.getMessage());}}
    private void camera(String side){try{File dir=new File(a.getCacheDir(),"lens_capture");dir.mkdirs();File f=new File(dir,"lens_"+UUID.randomUUID().toString().replace("-","")+".jpg");if(!f.createNewFile())throw new IOException("一時ファイル作成失敗");pendingPhoto=f.getName();pendingSide=side;pendingMeta=metadata("optical_"+side,selected());Uri u=Uri.parse("content://"+a.getPackageName()+".lensphoto/"+pendingPhoto);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        i.putExtra(MediaStore.EXTRA_OUTPUT, u);
        i.setClipData(ClipData.newRawUri("GT lens photo", u));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        setBusy(true);
        a.startActivityForResult(i, CAMERA);
        }catch(Exception e){clearCamera();setBusy(false);note.accept("カメラ起動失敗: "+e.getMessage()+"。別端末の写真追加も使用できます");}}
    private void clearCamera(){if(pendingPhoto!=null&&pendingPhoto.matches("lens_[a-f0-9]{32}\\.jpg")){Uri u=Uri.parse("content://"+a.getPackageName()+".lensphoto/"+pendingPhoto);a.revokeUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);new File(new File(a.getCacheDir(),"lens_capture"),pendingPhoto).delete();}pendingPhoto=pendingSide=pendingMeta=null;}
    private void pick(int req){try{a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),req);}catch(Exception e){note.accept("画像選択失敗: "+e.getMessage());}}
    boolean onResult(int req,int result,Intent data){if(req==CAMERA){if(pendingPhoto==null){setBusy(false);return true;}if(result!=Activity.RESULT_OK){clearCamera();setBusy(false);return true;}File f=new File(new File(a.getCacheDir(),"lens_capture"),pendingPhoto);String side=pendingSide,meta=pendingMeta;setBusy(true);io.execute(()->{String message;try(InputStream in=new FileInputStream(f)){storePhoto(in,side,meta,"camera");message="レンズ写真を保存しました";}catch(Exception e){message="レンズ撮影保存失敗: "+e.getMessage();}final String resultMessage=message;handler.post(()->{clearCamera();if(!closed){setBusy(false);note.accept(resultMessage);updatePreview();}});});return true;}
        if(req==IMPORT_LEFT||req==IMPORT_RIGHT){if(result==Activity.RESULT_OK&&data!=null&&data.getData()!=null){String side=req==IMPORT_LEFT?"left":"right";String meta=metadata("optical_import_"+side,selected())+"capture_time=unknown; import time only\n";Uri uri=data.getData();setBusy(true);io.execute(()->{try(InputStream in=a.getContentResolver().openInputStream(uri)){storePhoto(in,side,meta,"import");done("レンズ写真を追加しました");}catch(Exception e){done("写真追加失敗: "+e.getMessage());}});}return true;}
        if(req==BUNDLE){if(result==Activity.RESULT_OK&&data!=null&&data.getData()!=null){Uri uri=data.getData();String snapshot=log.get();String meta=metadata("export",selected());setBusy(true);io.execute(()->writeZip(uri,snapshot,meta));}return true;}return false;}
    private void storePhoto(InputStream in,String side,String meta,String source)throws IOException{if(in==null||!("left".equals(side)||"right".equals(side)))throw new IOException("画像入力不正");File tmp=new File(session,name(side,"tmp"));try{try(OutputStream out=new FileOutputStream(tmp)){copy(in,out,64L*1024*1024);}BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeFile(tmp.getPath(),o);if(o.outWidth<=0||o.outHeight<=0)throw new IOException("画像形式を認識できません");String mime=o.outMimeType;String ext="image/jpeg".equals(mime)?"jpg":"image/png".equals(mime)?"png":"image/webp".equals(mime)?"webp":"image/heif".equals(mime)||"image/heic".equals(mime)?"heic":"img";File dest=new File(session,name(side,ext));if(!tmp.renameTo(dest))throw new IOException("画像確定失敗");textFile(dest.getName()+".txt",meta+"source="+source+"\nimage_width="+o.outWidth+"\nimage_height="+o.outHeight+"\nmime="+mime+"\n");}finally{tmp.delete();}}
    private static void copy(InputStream in,OutputStream out,long max)throws IOException{byte[] b=new byte[32768];int n;long total=0;while((n=in.read(b))!=-1){if(n==0)continue;total+=n;if(total>max)throw new IOException("ファイルサイズ上限超過");out.write(b,0,n);}}
    String measurementContext(){return metadata("diagnostic_context",pattern!=null&&pattern.isShowing()?pattern.getDisplay():selected());}
    void recordCsv(File csv,String meta){if(csv==null||!csv.isFile())return;try(InputStream in=new FileInputStream(csv);OutputStream out=new FileOutputStream(new File(session,csv.getName()))){copy(in,out,16*1024*1024);textFile(csv.getName()+".txt",meta);}catch(Exception e){note.accept("診断セットへのCSV追加失敗: "+e.getMessage());}}
    private void export(){try{a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"GT_Visual_"+session.getName()+".zip"),BUNDLE);}catch(Exception e){note.accept("ZIP保存先の選択失敗: "+e.getMessage());}}
    private void writeZip(Uri uri,String snapshot,String meta){try(OutputStream raw=a.getContentResolver().openOutputStream(uri,"w")){if(raw==null)throw new IOException("保存先を開けません");try(ZipOutputStream zip=new ZipOutputStream(raw)){File[] files=session.listFiles();if(files!=null)for(File f:files){if(!f.isFile()||f.getName().endsWith(".tmp"))continue;zip.putNextEntry(new ZipEntry(f.getName()));try(InputStream in=new FileInputStream(f)){copy(in,zip,64L*1024*1024);}zip.closeEntry();}for(String[] entry:new String[][]{{"screen_log.txt",snapshot},{"export_metadata.txt",meta+"\nFW hashes describe selection or last transfer, not readback.\nImages are not simultaneous.\n"}}){zip.putNextEntry(new ZipEntry(entry[0]));zip.write(entry[1].getBytes(StandardCharsets.UTF_8));zip.closeEntry();}}done("診断セットZIP保存完了");}catch(Exception e){done("ZIP保存失敗: "+e.getMessage());}}
    private void done(String message){handler.post(()->{if(closed)return;setBusy(false);note.accept(message);updatePreview();});}
    private void updatePreview(){if(closed||screen==null)return;previewLatest(screen,"android_");previewLatest(left,"left_");previewLatest(right,"right_");}
    private void previewLatest(ImageView v,String prefix){File[] fs=session.listFiles((dir,n)->n.startsWith(prefix)&&!n.endsWith(".txt")&&!n.endsWith(".tmp"));if(fs==null||fs.length==0)return;Arrays.sort(fs,Comparator.comparingLong(File::lastModified));File f=fs[fs.length-1];BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeFile(f.getPath(),o);o.inSampleSize=1;while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>1000)o.inSampleSize*=2;o.inJustDecodeBounds=false;v.setImageBitmap(BitmapFactory.decodeFile(f.getPath(),o));}
    private void showPattern(){Display d=selected();if(d==null){note.accept("外部画面を選択してください");return;}hidePattern();try{pattern=new Presentation(a,d);pattern.setContentView(new View(pattern.getContext()){
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);@Override protected void onDraw(Canvas c){int w=getWidth(),h=getHeight();c.drawColor(Color.BLACK);int[] colors={0xff325ca8,0xff248c62,0xffa86624,0xff713e99};for(int i=0;i<16;i++){float l=i*w/16f,r=(i+1)*w/16f;p.setColor(colors[i%4]);c.drawRect(l,0,r,h,p);p.setColor(Color.WHITE);p.setStrokeWidth(2);c.drawLine(l,0,l,h,p);p.setTextSize(Math.max(12,w/100f));c.drawText("X"+Math.round(l),l+4,h*.40f,p);c.drawText("#"+(i+1),l+4,h*.60f,p);}p.setColor(Color.WHITE);p.setStrokeWidth(4);c.drawRect(0,0,w,5,p);c.drawRect(0,h-5,w,h,p);c.drawRect(0,0,5,h,p);c.drawRect(w-5,0,w,h,p);p.setTextSize(Math.max(16,w/65f));c.drawText("GT TEST  "+w+" x "+h,12,h*.12f,p);for(int y=1;y<8;y++){float yy=y*h/8f;p.setStrokeWidth(1);c.drawLine(0,yy,w,yy,p);}p.setStrokeWidth(4);c.drawLine(w/2f,0,w/2f,h,p);}
    });pattern.show();patternId="LEGACY_16";note.accept("座標テストパターン表示。実測解像度はPNG/画面情報を参照");}catch(Exception e){pattern=null;note.accept("パターン表示失敗: "+e.getMessage());}}
    // Host-only test patterns: no USB control, no FW commands, no timed flashing.
    private void showProbe(final String kind) {
        Display d=selected();
        if(d==null){note.accept("外部ディスプレイを選択してください");return;}
        hidePattern();
        try {
            pattern=new Presentation(a,d);
            pattern.setContentView(new View(pattern.getContext()) {
                final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
                void line(Canvas c,float x1,float y1,float x2,float y2,int color,float width){
                    p.setColor(color);p.setStrokeWidth(width);c.drawLine(x1,y1,x2,y2,p);
                }
                void label(Canvas c,String text,float x,float y,float size){
                    p.setTypeface(Typeface.MONOSPACE);p.setTextSize(size);p.setColor(Color.WHITE);
                    p.setShadowLayer(2f,0f,0f,Color.BLACK);c.drawText(text,x,y,p);p.clearShadowLayer();
                }
                @Override protected void onDraw(Canvas c){
                    final int w=getWidth(),h=getHeight();if(w<=0||h<=0)return;
                    c.drawColor(Color.BLACK);
                    // Coordinates refer to actual View size, not a presumed physical mode.
                    final int cols=16,rows=8;
                    final float cw=w/(float)cols,ch=h/(float)rows;
                    final float fs=Math.max(9,Math.min(cw/7.5f,ch/3.2f));
                    final int[] palette={0xff235eaa,0xff24694a,0xff8c481b,0xff623887};
                    if("XY_MAP".equals(kind)){
                        for(int y=0;y<rows;y++)for(int x=0;x<cols;x++){
                            float l=x*cw,t=y*ch,r=(x+1)*cw,b=(y+1)*ch;
                            int v=palette[(x+2*y)%4];
                            if((y&1)==1)v=Color.rgb(Color.red(v)*3/4,Color.green(v)*3/4,Color.blue(v)*3/4);
                            p.setColor(v);c.drawRect(l,t,r,b,p);
                            line(c,l,t,r,t,0xffdddddd,1.5f);line(c,l,t,l,b,0xffdddddd,1.5f);
                            label(c,String.format(Locale.US,"%02d:%d",x+1,y+1),l+4,t+fs+3,fs);
                            label(c,"X"+Math.round(l),l+4,t+fs*2+6,fs*.85f);
                            label(c,"Y"+Math.round(t),l+4,t+fs*3+8,fs*.85f);
                            // Mid-column mark reveals 80px half-cell truncation at 2560 width.
                            line(c,l+cw/2,t+ch*.77f,l+cw/2,b,0xfff7d36b,2f);
                        }
                    } else {
                        // A mostly black input with unique, row-separated bright rectangles.
                        // Any visible copies in other regions are easy to locate in a photo.
                        int[] xs={0,3,4,7,8,9,10,12,15};
                        int[] ys={0,1,5,2,6,1,4,3,7};
                        for(int i=0;i<xs.length;i++){
                            float l=xs[i]*cw,t=ys[i]*ch;
                            p.setColor(palette[i%4]);c.drawRect(l+2,t+2,l+cw-2,t+ch-2,p);
                            line(c,l+2,t+2,l+cw-2,t+2,Color.WHITE,2);
                            line(c,l+2,t+2,l+2,t+ch-2,Color.WHITE,2);
                            label(c,"M"+(i+1),l+5,t+fs+3,fs);
                            label(c,"X"+Math.round(l),l+5,t+fs*2+6,fs*.85f);
                            label(c,"Y"+Math.round(t),l+5,t+fs*3+8,fs*.85f);
                        }
                        // Dim orientation guides; not a flashing pattern.
                        line(c,0,h/2f,w,h/2f,0xff363636,1);
                        line(c,w/2f,0,w/2f,h,0xff363636,1);
                    }
                    line(c,1,1,w-2,1,Color.WHITE,2);line(c,1,h-2,w-2,h-2,Color.WHITE,2);
                    line(c,1,1,1,h-2,Color.WHITE,2);line(c,w-2,1,w-2,h-2,Color.WHITE,2);
                }
            });
            pattern.show();patternId=kind;
            note.accept("追加テストパターン: "+kind+"（FW変更なし）");
        }catch(Exception e){hidePattern();note.accept("パターン表示失敗: "+e.getMessage());}
    }
    private void hidePattern(){Presentation old=pattern;pattern=null;borderView=null;patternId="none";if(borderPanel!=null)borderPanel.setVisibility(View.GONE);if(old!=null)old.dismiss();}
    void close(){closed=true;hidePattern();io.shutdown();}
}
