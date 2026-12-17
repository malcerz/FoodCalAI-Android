package pl.malcerz.foodcalai;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import java.lang.Process; // Native child process, not android.os.Process
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.regex.*;

public class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancel = new AtomicBoolean();
    private volatile Process process;
    private volatile boolean busy;
    private TextView modelLabel, projLabel, photoLabel, status, output;
    private ImageView preview;
    private Button modelButton, projButton, photoButton, cameraButton, run, stop, share, clear, updateButton, suiteButton;
    private volatile boolean suiteMode;
    private volatile String suiteLabel="";
    private EditText threads, context, layers, tokens, timeout, prompt, reference, imageTokens;
    private Spinner backend;
    private CheckBox mmprojCpu, flashOff, mmvqOff, serializeVk, noFusionVk;
    private File model, projector, image;
    private String modelName="", projName="", imageName="";
    private String lastReport="";
    private static final String DEFAULT_PROMPT = "Analyze this meal image. Identify visible foods and estimate each portion weight in grams. Estimate total calories (kcal), protein, fat and carbohydrates in grams. Give a plausible calorie range and explain uncertainty from hidden ingredients. Return concise JSON with ingredients (name, grams, kcal), total_kcal, protein_g, fat_g, carbohydrate_g, kcal_low, kcal_high, uncertainty. Do not invent precise measurements.";
    private int dp(int x) { return (int)(x*getResources().getDisplayMetrics().density+0.5f); }
    private LinearLayout root;
    private TextView text(String s) { TextView t=new TextView(this); t.setText(s); t.setTextSize(15); root.addView(t); return t; }
    private Button button(String s,Runnable action) { Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setOnClickListener(v->action.run()); root.addView(b); return b; }
    private EditText field(String label,String value,boolean numeric) {
        text(label); EditText e=new EditText(this);
        if(numeric) e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        else { e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE); e.setMinLines(3); }
        e.setText(value); root.addView(e); return e;
    }
    private CheckBox check(String label,boolean value) { CheckBox c=new CheckBox(this); c.setText(label); c.setChecked(value); root.addView(c); return c; }
    private File executable(String b) {return new File(getApplicationInfo().nativeLibraryDir,"libfoodcal_"+b+".so");}
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView scroll=new ScrollView(this); root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(16),dp(26),dp(16),dp(28)); scroll.addView(root); setContentView(scroll);
        TextView title=text("FoodCalAI • "+versionName()); title.setTextSize(23); title.setTypeface(null,Typeface.BOLD);
        text(Build.MANUFACTURER+" "+Build.MODEL+" / Android "+Build.VERSION.RELEASE+" / "+Build.SUPPORTED_ABIS[0]);
        text("Lokalny benchmark GGUF. Zdjęcia nie są wysyłane. Model i projektor muszą pochodzić z tej samej konwersji.");
        modelButton=button("Wybierz model GGUF",()->pick(1,"*/*")); modelLabel=text("Nie wybrano modelu");
        projButton=button("Wybierz projektor mmproj",()->pick(2,"*/*")); projLabel=text("Nie wybrano projektora");
        photoButton=button("Wybierz zdjęcie",()->pick(3,"image/*")); photoLabel=text("Nie wybrano zdjęcia");
        cameraButton=button("Zrób zdjęcie (pełna rozdzielczość)",this::takePhoto);
        preview=new ImageView(this); preview.setAdjustViewBounds(true); preview.setMaxHeight(dp(240)); root.addView(preview,new LinearLayout.LayoutParams(-1,-2));
        model=new File(getFilesDir(),"model.gguf"); projector=new File(getFilesDir(),"mmproj.gguf"); image=new File(getFilesDir(),"meal.jpg");
        android.content.SharedPreferences prefs=getPreferences(MODE_PRIVATE);
        modelName=prefs.getString("model",""); projName=prefs.getString("projector",""); imageName=prefs.getString("image","");
        refreshFiles();
        text("Backend"); backend=new Spinner(this); ArrayList<String> backends=new ArrayList<>(); backends.add("cpu"); if(executable("vulkan").isFile()&&Build.VERSION.SDK_INT>=28) backends.add("vulkan"); backend.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,backends)); root.addView(backend);
        if(backends.size()==1) text(Build.VERSION.SDK_INT<28?"Vulkan wymaga Androida 9 (API 28) lub nowszego. CPU: wersja bazowa.":"Vulkan niedostępny w tym APK. CPU: wersja bazowa.");
        threads=field("Wątki CPU","6",true); context=field("Kontekst (tokeny)","4096",true); layers=field("Warstwy GPU (tylko Vulkan)","99",true); tokens=field("Maks. tokenów odpowiedzi","768",true); timeout=field("Limit czasu (sekundy)","600",true);
        mmprojCpu=check("Projektor mmproj na CPU (zalecane na Adreno)",true);
        flashOff=check("Wyłącz flash attention (zalecane na Adreno)",true);
        mmvqOff=check("Wymuś MMVQ w Vulkanie (Q4_K na Adreno)",true);
        serializeVk=check("Serializuj submity Vulkana (diagnostyka Adreno)",false);
        noFusionVk=check("Wyłącz fuzję kerneli Vulkana (diagnostyka Adreno)",false);
        imageTokens=field("Tokeny obrazu (min i max)","1024",true);
        reference=field("Kalorie referencyjne (opcjonalnie, kcal)","",true);
        prompt=field("Polecenie modelu (identyczne dla porównań)",DEFAULT_PROMPT,false);
        run=button("Uruchom benchmark",this::startRun); stop=button("Przerwij",()->{cancel.set(true); Process p=process;if(p!=null)p.destroy();}); stop.setEnabled(false);
        share=button("Udostępnij raport TXT",this::shareReport); share.setEnabled(false);
        clear=button("Usuń zaimportowane pliki",()->new AlertDialog.Builder(this).setMessage("Usunąć lokalne kopie modelu, projektora i zdjęcia?").setPositiveButton("Usuń",(d,w)->{model.delete();projector.delete();image.delete();modelName=projName=imageName="";saveNames();refreshFiles();}).setNegativeButton("Anuluj",null).show());
        suiteButton=button("Uruchom zestaw testów (auto)",this::startSuite);
        updateButton=button("Sprawdź aktualizacje",()->checkUpdate(true));
        status=text("Gotowy."); output=text(""); output.setTextIsSelectable(true); output.setTypeface(Typeface.MONOSPACE); output.setTextSize(12);
        checkUpdate(false);
    }

    // Autoupdate: compare the SHA-256 of the installed APK with the digest of
    // the prerelease asset on GitHub; download and hand to the system installer.
    private static final String UPDATE_API="https://api.github.com/repos/malcerz/FoodCalAI-Android/releases/latest";
        private String versionName(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception e){return "?";}}
    private void checkUpdate(boolean manual) {
        worker.execute(()->{
            try {
                String json=fetchText(UPDATE_API);
                String digest=null,url=null;
                Matcher m=Pattern.compile("\"name\":\\s*\"FoodCalAI-[^\"]+\\.apk\"[\\s\\S]*?\"digest\":\\s*\"sha256:([0-9a-f]+)\"[\\s\\S]*?\"browser_download_url\":\\s*\"([^\"]+)\"").matcher(json);
                if(m.find()){digest=m.group(1);url=m.group(2);}
                if(url==null||digest==null)throw new IOException("Brak assetu APK w Release");
                String mine=sha256(new File(getApplicationInfo().sourceDir));
                if(digest.equals(mine)){ if(manual)ui.post(()->status.setText("Masz najnowszą wersję.")); return; }
                final String dl=url;
                ui.post(()->new AlertDialog.Builder(this).setTitle("Dostępna aktualizacja")
                    .setMessage("W najnowszym Release jest nowszy APK. Pobrać i zainstalować?")
                    .setPositiveButton("Pobierz i zainstaluj",(d,w)->downloadUpdate(dl))
                    .setNegativeButton("Później",null).show());
            } catch(Exception e){ if(manual)ui.post(()->status.setText("Aktualizacja: "+e)); }
        });
    }
    private String fetchText(String u) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(u).openConnection();
        c.setRequestProperty("Accept","application/vnd.github+json");
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        try(InputStream in=c.getInputStream()){ return new String(in.readAllBytes(),StandardCharsets.UTF_8); }
        finally { c.disconnect(); }
    }
    private String sha256(File f) throws Exception {
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(f)){ byte[] buf=new byte[1<<16]; int n; while((n=in.read(buf))>0)md.update(buf,0,n); }
        StringBuilder sb=new StringBuilder(); for(byte b:md.digest())sb.append(String.format(Locale.US,"%02x",b));
        return sb.toString();
    }
    private void downloadUpdate(String url) {
        status.setText("Pobieranie aktualizacji…");
        worker.execute(()->{
            try {
                File out=new File(getCacheDir(),"update.apk");
                HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
                c.setConnectTimeout(15000); c.setReadTimeout(60000);
                long total=c.getContentLengthLong(),done=0;
                try(InputStream in=c.getInputStream();OutputStream os=new FileOutputStream(out)){
                    byte[] buf=new byte[1<<16]; int n;
                    while((n=in.read(buf))>0){ os.write(buf,0,n); done+=n;
                        if(total>0){ final int pct=(int)(done*100/total); ui.post(()->status.setText("Pobieranie aktualizacji: "+pct+"%")); } }
                } finally { c.disconnect(); }
                ui.post(()->installUpdate());
            } catch(Exception e){ ui.post(()->status.setText("Aktualizacja: "+e)); }
        });
    }
    private void installUpdate() {
        if(Build.VERSION.SDK_INT>=26&&!getPackageManager().canRequestPackageInstalls()){
            status.setText("Zezwól na instalowanie aplikacji z tego źródła i spróbuj ponownie.");
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())));
            return;
        }
        Uri uri=Uri.parse("content://pl.malcerz.foodcalai.apk/update.apk");
        Intent i=new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri,"application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }
    private void saveNames() {getPreferences(MODE_PRIVATE).edit().putString("model",modelName).putString("projector",projName).putString("image",imageName).apply();}
    private String size(File f) {return String.format(Locale.US,"%.2f GB",f.length()/1e9);}
    private void refreshFiles() {
        modelLabel.setText(model.isFile()?modelName+" · "+size(model):"Nie wybrano modelu");
        projLabel.setText(projector.isFile()?projName+" · "+size(projector):"Nie wybrano projektora");
        photoLabel.setText(image.isFile()?imageName:"Nie wybrano zdjęcia");
        preview.setImageDrawable(null);
        if(image.isFile()) {BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=3; preview.setImageBitmap(BitmapFactory.decodeFile(image.getAbsolutePath(),o));}
    }
    private void pick(int id,String type) {
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT); i.setType(type); i.addCategory(Intent.CATEGORY_OPENABLE);
        try {startActivityForResult(i,id);} catch(Exception e){status.setText(e.toString());}
    }
    private Uri cameraUri;
    private void takePhoto() {
        try {
            ContentValues v=new ContentValues(); v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"FoodCalAI-"+System.currentTimeMillis()+".jpg"); v.put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
            if(Build.VERSION.SDK_INT<29){pick(3,"image/*"); return;}
            cameraUri=getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v);
            if(cameraUri==null)throw new IOException("Nie można utworzyć zdjęcia");
            Intent i=new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE); i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT,cameraUri); i.setClipData(ClipData.newRawUri("image",cameraUri)); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(i,4);
        } catch(Exception e){status.setText(e.toString()); if(cameraUri!=null){getContentResolver().delete(cameraUri,null,null);cameraUri=null;}}
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==4){Uri u=cameraUri;cameraUri=null;if(result==RESULT_OK&&u!=null)importFile(3,u);else if(u!=null)getContentResolver().delete(u,null,null);return;}
                if(result==RESULT_OK&&data!=null&&data.getData()!=null&&request>=1&&request<=3)importFile(request,data.getData());
    }
    private String name(Uri u) {try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return c.getString(0);}catch(Exception ignored){}return u.getLastPathSegment();}
    private void setBusy(boolean b) {
        busy=b;modelButton.setEnabled(!b);projButton.setEnabled(!b);photoButton.setEnabled(!b);cameraButton.setEnabled(!b);run.setEnabled(!b);clear.setEnabled(!b);backend.setEnabled(!b);mmprojCpu.setEnabled(!b);flashOff.setEnabled(!b);mmvqOff.setEnabled(!b);serializeVk.setEnabled(!b);noFusionVk.setEnabled(!b);stop.setEnabled(b);suiteButton.setEnabled(!b);updateButton.setEnabled(!b);share.setEnabled(!b&&!lastReport.isEmpty());
        if(b)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void importFile(int kind,Uri uri) {
        if(busy)return; cancel.set(false);setBusy(true);
        final File target=kind==1?model:kind==2?projector:image;
        final File temp=new File(target.getPath()+".part");
        final String filename=name(uri);
        status.setText("Importowanie: "+filename);
        worker.execute(()->{
            try {
                temp.delete();
                if(kind==3) {
                    // Normalize image orientation and bound resolution, avoiding loading full camera bitmap.
                    Bitmap bmp;
                    if(Build.VERSION.SDK_INT>=28){
                        bmp=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),uri),(decoder,info,src)->{
                            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                            float s=Math.min(1f,1600f/Math.max(w,h));decoder.setTargetSize(Math.max(1,(int)(w*s)),Math.max(1,(int)(h*s)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        });
                    }else{
                        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
                        try(InputStream in=getContentResolver().openInputStream(uri)){BitmapFactory.decodeStream(in,null,opts);}
                        opts.inJustDecodeBounds=false;opts.inSampleSize=1;while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>1600)opts.inSampleSize*=2;
                        try(InputStream in=getContentResolver().openInputStream(uri)){bmp=BitmapFactory.decodeStream(in,null,opts);}
                    }
                    if(bmp==null)throw new IOException("Nieprawidłowy obraz");
                    try(FileOutputStream out=new FileOutputStream(temp)){if(!bmp.compress(Bitmap.CompressFormat.JPEG,93,out))throw new IOException("JPEG encode failed");}finally{bmp.recycle();}
                }else{
                    long total=0,last=0;
                    try(InputStream in=getContentResolver().openInputStream(uri);FileOutputStream out=new FileOutputStream(temp)){
                        if(in==null)throw new IOException("Brak dostępu do pliku");
                        byte[] magic=new byte[4];int got=0;while(got<4){int n=in.read(magic,got,4-got);if(n<0)break;got+=n;}if(got!=4||!Arrays.equals(magic,new byte[]{71,71,85,70}))throw new IOException("Plik nie jest GGUF");
                        out.write(magic);total=4;
                        byte[] buffer=new byte[1024*1024];int n;
                        while((n=in.read(buffer))!=-1){if(cancel.get())throw new InterruptedIOException("Anulowano");out.write(buffer,0,n);total+=n;if(total-last>=64L*1024*1024){last=total;final long t=total;ui.post(()->status.setText(String.format(Locale.US,"Import %s: %.2f GB",filename,t/1e9)));}}
                    }
                }
                if(cancel.get())throw new InterruptedIOException("Anulowano");
                android.system.Os.rename(temp.getAbsolutePath(),target.getAbsolutePath());
                ui.post(()->{if(kind==1)modelName=filename;else if(kind==2)projName=filename;else imageName=filename;saveNames();refreshFiles();status.setText("Zaimportowano "+filename);setBusy(false);});
            }catch(Throwable e){temp.delete();ui.post(()->{status.setText("Import: "+e);setBusy(false);});}
        });
    }
    private int number(EditText e,int min,int max){int n=Integer.parseInt(e.getText().toString());if(n<min||n>max)throw new IllegalArgumentException("Zakres: "+min+"–"+max);return n;}
    private String batteryTemp(){Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(i==null)return "n/a";int v=i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);return v==Integer.MIN_VALUE?"n/a":String.format(Locale.US,"%.1f C",v/10.0);}
    private long charge(){return ((BatteryManager)getSystemService(BATTERY_SERVICE)).getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);}
    private long current(){return ((BatteryManager)getSystemService(BATTERY_SERVICE)).getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);}
    private int thermal(){return Build.VERSION.SDK_INT>=29?((PowerManager)getSystemService(POWER_SERVICE)).getCurrentThermalStatus():-1;}
    private String memory(){ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();((ActivityManager)getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(m);return String.format(Locale.US,"%.2f / %.2f GiB",m.availMem/1073741824.0,m.totalMem/1073741824.0);}
    private long rss(long pid){
        if(pid<=0)return -1;
        try(BufferedReader r=new BufferedReader(new FileReader("/proc/"+pid+"/status"))){String line;while((line=r.readLine())!=null)if(line.startsWith("VmHWM:"))return Long.parseLong(line.trim().split("\\s+")[1]);}catch(Throwable ignored){}return -1;
    }
    private void startRun(){
        if(busy)return;
        if(!model.isFile()||!projector.isFile()||!image.isFile()){status.setText("Wybierz model, projektor i zdjęcie.");return;}
        try{
            final int t=number(threads,1,16),c=number(context,1024,32768),g=number(layers,0,999),n=number(tokens,16,4096),limit=number(timeout,10,3600),it=number(imageTokens,64,4096);
            final String b=backend.getSelectedItem().toString(),p=prompt.getText().toString(),ref=reference.getText().toString();
            if(p.trim().isEmpty())throw new IllegalArgumentException("Puste polecenie");
            if(!executable(b).isFile())throw new IOException("Brak silnika "+b);
            final boolean mc=mmprojCpu.isChecked(),fo=flashOff.isChecked(),mv=mmvqOff.isChecked(),sv=serializeVk.isChecked(),nf=noFusionVk.isChecked();
            ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();((ActivityManager)getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
            long need=model.length()+projector.length()+512L*1024*1024;
            if(need>mi.availMem){
                new AlertDialog.Builder(this).setTitle("Mało wolnej pamięci RAM")
                    .setMessage(String.format(Locale.US,"Model+projektor+bufory potrzebują ok. %.2f GiB, a wolne jest %.2f GiB. Proces native może się wysypać (exit 139). Zamknij inne aplikacje albo wybierz mniejszą kwantyzację. Kontynuować mimo to?",need/1073741824.0,mi.availMem/1073741824.0))
                    .setPositiveButton("Kontynuuj",(d,w)->launch(b,t,c,g,n,limit,p,ref,mc,fo,mv,sv,nf,it))
                    .setNegativeButton("Anuluj",null).show();
                return;
            }
            launch(b,t,c,g,n,limit,p,ref,mc,fo,mv,sv,nf,it);
        }catch(Exception e){status.setText(e.toString());}
    }
    private void launch(String b,int t,int c,int g,int n,int limit,String p,String ref,boolean mc,boolean fo,boolean mv,boolean sv,boolean nf,int it){
        cancel.set(false);setBusy(true);output.setText("");status.setText("Uruchamianie "+b+"…");
        worker.execute(()->executeRun(b,t,c,g,n,limit,p,ref,mc,fo,mv,sv,nf,it));
    }
    private String executeRun(String b,int t,int c,int g,int n,int limit,String promptText,String ref,boolean mc,boolean fo,boolean mv,boolean sv,boolean nf,int it){
        ArrayList<String> cmd=new ArrayList<>(Arrays.asList(executable(b).getAbsolutePath(),"-m",model.getAbsolutePath(),"--mmproj",projector.getAbsolutePath(),"--image",image.getAbsolutePath(),"-p",promptText,"-t",""+t,"-c",""+c,"-n",""+n,"-ngl",""+(b.equals("cpu")?0:g),"--temp","0","--seed","42"));
        if(b.equals("cpu")||g==0||mc)cmd.add("--no-mmproj-offload");
        if(fo){cmd.add("--flash-attn");cmd.add("off");}
        cmd.add("--image-min-tokens");cmd.add(""+it);cmd.add("--image-max-tokens");cmd.add(""+it);
        // Android java.lang.Process does not expose pid(). The shell prints its PID,
        // then exec replaces that same process with the native binary. Arguments remain separate.
        cmd.addAll(0,Arrays.asList("/system/bin/sh","-c","printf 'FOODCAL_PID=%s\\n' \"$$\"; exec \"$@\"","foodcal"));
        AtomicLong childPid=new AtomicLong(-1);
        StringBuilder log=new StringBuilder(); Object lock=new Object();
        long q0=charge(),start=SystemClock.elapsedRealtime(),peak=-1,samples=0;double sumCurrent=0;
        String temp0=batteryTemp(),mem0=memory();int therm0=thermal(),exit=-999;
        String state="ERROR";Thread reader=null;
        try{
            ProcessBuilder pb=new ProcessBuilder(cmd);pb.directory(getFilesDir());pb.redirectErrorStream(true);pb.environment().put("LD_LIBRARY_PATH",getApplicationInfo().nativeLibraryDir);if(b.equals("vulkan")&&mv)pb.environment().put("GGML_VK_FORCE_MMVQ","1");if(b.equals("vulkan")&&sv)pb.environment().put("GGML_VK_SERIALIZE_SUBMISSIONS","1");if(b.equals("vulkan")&&nf)pb.environment().put("GGML_VK_DISABLE_FUSION","1");
            Process child=pb.start();process=child;child.getOutputStream().close();
            reader=new Thread(()->{
                try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))){
                    String first=in.readLine();
                    if(first!=null){
                        if(first.startsWith("FOODCAL_PID=")){
                            try{childPid.set(Long.parseLong(first.substring("FOODCAL_PID=".length()).trim()));}catch(NumberFormatException ignored){}
                        }
                        synchronized(lock){log.append(first).append('\n');}
                    }
                    char[] buf=new char[2048];int count;
                    while((count=in.read(buf))!=-1){synchronized(lock){log.append(buf,0,count);if(log.length()>300000)log.delete(0,log.length()-300000);}}
                }catch(IOException ignored){}
            },"native-log");reader.start();
            while(true){
                long elapsed=SystemClock.elapsedRealtime()-start;
                peak=Math.max(peak,rss(childPid.get()));long cur=current();if(cur!=Long.MIN_VALUE&&Math.abs(cur)<20000000){sumCurrent+=cur;samples++;}
                if(cancel.get()||elapsed>=limit*1000L){state=cancel.get()?"CANCELLED":"TIMEOUT";child.destroy();if(!child.waitFor(2,TimeUnit.SECONDS))child.destroyForcibly();child.waitFor(3,TimeUnit.SECONDS);break;}
                if(child.waitFor(1,TimeUnit.SECONDS)){exit=child.exitValue();state=exit==0?"EXIT 0":"NATIVE EXIT "+exit;break;}
                final long seconds=elapsed/1000;final long pk=peak;final String tail;
                synchronized(lock){tail=log.substring(Math.max(0,log.length()-5000));}
                ui.post(()->{status.setText(suiteLabel+b+" · "+seconds+" s · RSS "+(pk<0?"n/a":pk/1024+" MiB"));output.setText(tail);});
            }
            if(reader!=null)reader.join(3000);
        }catch(Throwable e){synchronized(lock){log.append("\n").append(e).append("\n");}state="ERROR "+e.getClass().getSimpleName();}
        finally{Process p=process;if(p!=null&&p.isAlive())p.destroyForcibly();process=null;}
        long elapsed=SystemClock.elapsedRealtime()-start,q1=charge();
        String full;
        synchronized(lock){full=log.toString();}
        String report="FoodCalAI "+versionName()+"\n"+new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",Locale.US).format(new Date())+
            "\n"+Build.MANUFACTURER+" "+Build.MODEL+" / Android "+Build.VERSION.RELEASE+" / "+Build.HARDWARE+
            "\nllama.cpp 571cefad8a0a65ffe1301f55d919b841d0da36bb"+
            "\nModel: "+modelName+" ("+model.length()+" bytes)\nProjector: "+projName+" ("+projector.length()+" bytes)\nImage: "+imageName+" ("+image.length()+" bytes)"+
            "\nBackend: "+b+" | threads "+t+" | context "+c+" | GPU layers "+(b.equals("cpu")?0:g)+" | max tokens "+n+" | temp 0 | seed 42 | mmproj CPU "+mc+" | flash-attn "+(fo?"off":"auto")+" | MMVQ force "+mv+" | serialize "+sv+" | no-fusion "+nf+" | image tokens "+it+
            "\nReference kcal: "+(ref.isEmpty()?"n/a":ref)+"\nStatus: "+state+"\nElapsed including load: "+String.format(Locale.US,"%.2f s",elapsed/1000.0)+
            "\nPeak child RSS sampled: "+(peak<0?"n/a":peak/1024+" MiB")+"\nAvailable / total RAM before: "+mem0+"; after: "+memory()+
            "\nBattery temperature: "+temp0+" -> "+batteryTemp()+" | thermal status "+therm0+" -> "+thermal()+
            "\nDevice charge delta (uAh, positive=discharge): "+(q0>0&&q1>0?Long.toString(q0-q1):"n/a")+
            "\nMean sampled device current (uA, negative=discharge): "+(samples>0?String.format(Locale.US,"%.0f",sumCurrent/samples):"n/a")+
            "\nBattery measures entire device, not model alone.\nPrompt: "+promptText+"\n=== NATIVE OUTPUT ===\n"+full;
        final String finish=state;if(!suiteMode)ui.post(()->{lastReport=report;output.setText(report);status.setText("Zakończono: "+finish);setBusy(false);});
        return report;
    }

    // Automatic test suite: fixed matrix over backend/toggles for the currently
    // imported model+projector+image, one native process per config, summary
    // first and full per-config reports after it. Cancel stops between/inside runs.
    private void startSuite(){
        if(busy)return;
        if(!model.isFile()||!projector.isFile()||!image.isFile()){status.setText("Wybierz model, projektor i zdjęcie.");return;}
        if(!executable("vulkan").isFile()||Build.VERSION.SDK_INT<28){status.setText("Zestaw testów wymaga Vulkana (Android 9+).");return;}
        final String p=prompt.getText().toString();
        if(p.trim().isEmpty()){status.setText("Puste polecenie");return;}
        cancel.set(false);suiteMode=true;setBusy(true);output.setText("");
        worker.execute(()->{
            String[][] cfg={
                {"cpu","0","false","false"},
                {"vulkan","99","false","false"},
                {"vulkan","99","true","false"},
                {"vulkan","99","false","true"},
                {"vulkan","99","true","true"}};
            String[] names={"CPU baseline","Vulkan bez przełączników","Vulkan serialize","Vulkan no-fusion","Vulkan serialize+no-fusion"};
            StringBuilder summary=new StringBuilder(),full=new StringBuilder();
            summary.append("FoodCalAI ").append(versionName()).append(" — zestaw testów\n")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",Locale.US).format(new Date())).append("\n")
                .append("Model: ").append(modelName).append(" (").append(model.length()).append(" bytes)\n")
                .append("Projector: ").append(projName).append("\nImage: ").append(imageName)
                .append("\nStałe: threads 6 | context 4096 | max tokens 256 | mmproj CPU true | flash-attn off | MMVQ force true | image tokens 1024\n\n");
            for(int i=0;i<cfg.length;i++){
                if(cancel.get()){summary.append("PRZERWANO przed: ").append(names[i]).append("\n");break;}
                suiteLabel="Test "+(i+1)+"/"+cfg.length+" "+names[i]+" · ";
                final String label=suiteLabel;
                ui.post(()->status.setText(label+"start…"));
                String report=executeRun(cfg[i][0],6,4096,Integer.parseInt(cfg[i][1]),256,600,p,"",true,true,true,
                    Boolean.parseBoolean(cfg[i][2]),Boolean.parseBoolean(cfg[i][3]),1024);
                String st="?";Matcher m=Pattern.compile("Status: ([^\\n]+)").matcher(report);if(m.find())st=m.group(1);
                String el="?";m=Pattern.compile("Elapsed including load: ([^\\n]+)").matcher(report);if(m.find())el=m.group(1);
                String enc="?";m=Pattern.compile("encoding done in (\\d+) ms").matcher(report);if(m.find())enc=m.group(1)+" ms";
                String tail=report.substring(Math.max(0,report.length()-400)).replace("\n"," ");
                summary.append(i+1).append(". ").append(names[i]).append(" | ").append(st)
                    .append(" | elapsed ").append(el).append(" | encoding ").append(enc)
                    .append("\n   koniec wyjścia: ").append(tail).append("\n");
                full.append("\n===== ").append(names[i]).append(" =====\n").append(report).append("\n");
                final String sofar=summary.toString();
                ui.post(()->output.setText(sofar));
            }
            suiteLabel="";suiteMode=false;
            final String all=summary.toString()+full.toString();
            ui.post(()->{lastReport=all;output.setText(all);status.setText("Zestaw testów zakończony.");setBusy(false);});
        });
    }
    private void shareReport(){if(lastReport.isEmpty())return;Intent i=new Intent(Intent.ACTION_SEND);i.setType("text/plain");i.putExtra(Intent.EXTRA_SUBJECT,"FoodCalAI benchmark");i.putExtra(Intent.EXTRA_TEXT,lastReport);startActivity(Intent.createChooser(i,"Udostępnij raport"));}
    @Override protected void onDestroy(){cancel.set(true);Process p=process;if(p!=null)p.destroy();worker.shutdown();super.onDestroy();}
}
