package com.sinir.agi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class MainActivity extends Activity {
    private static final int S = 64;
    private volatile Net net = new Net();
    private volatile boolean training;
    private Thread worker;
    private Bitmap picked, result;
    private ImageView preview, output;
    private EditText prompt, genPrompt;
    private TextView count, status;
    private Button add, train, generate, clear;
    private LinearLayout box;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(32, 32, 32, 64);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);

        text("1) Fotoğraf ekle");
        button("Telefondan fotoğraf seç", v -> {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            startActivityForResult(i, 1);
        });
        preview = image();
        prompt = input("Bu fotoğrafı anlat (ör: kırmızı araba)");
        add = button("Eğitim verisine ekle", v -> addSample());
        count = text("");
        text("2) Modeli eğit");
        train = button("Eğitimi başlat", v -> toggle());
        status = text("Hazır");
        text("3) Metinden görsel üret");
        genPrompt = input("Ne üretilsin?");
        generate = button("Üret", v -> generate());
        output = image();
        button("Galeriye kaydet", v -> saveToGallery());
        clear = button("Her şeyi sil", v -> new AlertDialog.Builder(this)
                .setMessage("Tüm örnekler ve model silinsin mi?")
                .setPositiveButton("Sil", (dialog, n) -> {
                    File[] all = getFilesDir().listFiles();
                    if (all != null) for (File f : all) f.delete();
                    net = new Net();
                    output.setImageDrawable(null);
                    result = null;
                    showCount();
                })
                .setNegativeButton("Vazgeç", null).show());

        File model = model();
        if (model.exists()) {
            try {
                net.load(model);
                status.setText("Kayıtlı model yüklendi");
            } catch (IOException e) {
                net = new Net();
                status.setText("Model okunamadı, yeniden eğitin");
            }
        }
        showCount();
    }

    private TextView text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(17);
        t.setPadding(0, 24, 0, 8);
        box.addView(t);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setOnClickListener(l);
        box.addView(b);
        return b;
    }

    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        box.addView(e);
        return e;
    }

    private ImageView image() {
        ImageView v = new ImageView(this);
        v.setAdjustViewBounds(true);
        box.addView(v, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    private File model() { return new File(getFilesDir(), "model.bin"); }

    private File[] samples() {
        File[] f = getFilesDir().listFiles((dir, n) -> n.endsWith(".png"));
        return f == null ? new File[0] : f;
    }

    private void showCount() { count.setText("Eğitim örneği: " + samples().length); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 1 || res != RESULT_OK || data == null || data.getData() == null) return;
        try {
            Uri uri = data.getData();
            Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), uri),
                    (decoder, info, source) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        int min = Math.min(info.getSize().getWidth(), info.getSize().getHeight());
                        decoder.setTargetSampleSize(Math.max(1, min / 512));
                    });
            int min = Math.min(b.getWidth(), b.getHeight());
            Bitmap square = Bitmap.createBitmap(b, (b.getWidth() - min) / 2, (b.getHeight() - min) / 2, min, min);
            picked = Bitmap.createScaledBitmap(square, S, S, true);
            preview.setImageBitmap(picked);
        } catch (Exception e) {
            toast("Fotoğraf açılamadı: " + e.getMessage());
        }
    }

    private void addSample() {
        String p = prompt.getText().toString().trim();
        if (picked == null || p.isEmpty()) { toast("Fotoğraf seçip açıklama yazın"); return; }
        String id = "s_" + System.currentTimeMillis();
        try (FileOutputStream o = new FileOutputStream(new File(getFilesDir(), id + ".png"))) {
            Files.write(new File(getFilesDir(), id + ".txt").toPath(), p.getBytes(StandardCharsets.UTF_8));
            picked.compress(Bitmap.CompressFormat.PNG, 100, o);
        } catch (IOException e) {
            toast("Kaydedilemedi: " + e.getMessage());
            return;
        }
        picked = null;
        preview.setImageDrawable(null);
        prompt.setText("");
        showCount();
    }

    private void busy(boolean b) {
        add.setEnabled(!b);
        generate.setEnabled(!b);
        clear.setEnabled(!b);
    }

    private void toggle() {
        if (training) {
            training = false;
            train.setEnabled(false);
            return;
        }
        if (samples().length == 0) { toast("Önce fotoğraf ekleyin"); return; }
        training = true;
        busy(true);
        train.setText("Eğitimi durdur");
        status.setText("Eğitim başlıyor...");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker = new Thread(this::learn);
        worker.start();
    }

    private void learn() {
        String message = "Eğitim durdu, model kaydedildi";
        try {
            File[] files = samples();
            int[][] pix = new int[files.length][S * S];
            float[][] txt = new float[files.length][];
            for (int i = 0; i < files.length; i++) {
                Bitmap b = BitmapFactory.decodeFile(files[i].getPath());
                b.getPixels(pix[i], 0, S, 0, 0, S, S);
                File t = new File(files[i].getPath().replace(".png", ".txt"));
                txt[i] = Net.encode(new String(Files.readAllBytes(t.toPath()), StandardCharsets.UTF_8));
            }
            int[] order = new int[files.length * S * S];
            for (int i = 0; i < order.length; i++) order[i] = i;
            Random r = new Random();
            for (int epoch = 1; training; epoch++) {
                for (int i = order.length - 1; i > 0; i--) {
                    int j = r.nextInt(i + 1), k = order[i];
                    order[i] = order[j];
                    order[j] = k;
                }
                double loss = 0;
                int done = 0, batch = 0;
                for (int k = 0; k < order.length && training; k++) {
                    int s = order[k] / (S * S), p = order[k] % (S * S), c = pix[s][p];
                    net.forward(coord(p % S, S), coord(p / S, S), txt[s]);
                    loss += net.backward(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f);
                    done++;
                    if (++batch == 32) { net.step(0.003f, batch); batch = 0; }
                }
                if (batch > 0) net.step(0.003f, batch);
                String info = String.format(Locale.US, "Tur %d  |  hata %.4f", epoch, loss / Math.max(1, done));
                Bitmap look = epoch % 5 == 0 ? render(txt[0], 96) : null;
                if (epoch % 10 == 0) net.save(model());
                runOnUiThread(() -> {
                    status.setText(info);
                    if (look != null) output.setImageBitmap(look);
                });
            }
            net.save(model());
        } catch (Exception e) {
            message = "Hata: " + e.getMessage();
        }
        training = false;
        String last = message;
        runOnUiThread(() -> {
            status.setText(last);
            train.setText("Eğitimi başlat");
            train.setEnabled(true);
            busy(false);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    private static float coord(int i, int n) { return (i + 0.5f) / n * 2 - 1; }

    private Bitmap render(float[] text, int n) {
        int[] px = new int[n * n];
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                float[] c = net.forward(coord(x, n), coord(y, n), text);
                px[y * n + x] = Color.rgb((int) (c[0] * 255), (int) (c[1] * 255), (int) (c[2] * 255));
            }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
    }

    private void generate() {
        String p = genPrompt.getText().toString().trim();
        if (p.isEmpty()) { toast("Bir açıklama yazın"); return; }
        if (!model().exists()) { toast("Önce modeli eğitin"); return; }
        float[] e = Net.encode(p);
        Random r = new Random();
        for (int i = 0; i < e.length; i++) e[i] += (float) r.nextGaussian() * 0.25f; // her seferinde farklı
        busy(true);
        train.setEnabled(false);
        worker = new Thread(() -> {
            Bitmap b = render(e, 256);
            runOnUiThread(() -> {
                result = b;
                output.setImageBitmap(b);
                busy(false);
                train.setEnabled(true);
            });
        });
        worker.start();
    }

    private void saveToGallery() {
        if (result == null) { toast("Önce görsel üretin"); return; }
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, "sinir_" + System.currentTimeMillis() + ".png");
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SinirAgi");
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) { toast("Kaydedilemedi"); return; }
        try (OutputStream o = getContentResolver().openOutputStream(uri)) {
            result.compress(Bitmap.CompressFormat.PNG, 100, o);
            toast("Galeriye kaydedildi");
        } catch (IOException e) {
            toast("Kaydedilemedi: " + e.getMessage());
        }
    }

    @Override
    protected void onDestroy() {
        training = false;
        super.onDestroy();
    }
}
