package com.sinir.agi;

import java.io.*;
import java.util.Locale;
import java.util.Random;

/** Sıfırdan yazılmış sinir ağı: (piksel konumu + metin) -> renk */
public class Net {
    static final int TEXT = 64, POS = 22, IN = TEXT + POS;
    private final int[] size = {IN, 96, 96, 96, 3};
    private final int L = size.length - 1;
    private final float[][] w = new float[L][], g = new float[L][], m = new float[L][], v = new float[L][];
    private final float[][] a = new float[L + 1][], d = new float[L][];
    private int t = 0;

    public Net() {
        Random r = new Random();
        a[0] = new float[IN];
        for (int l = 0; l < L; l++) {
            int in = size[l], out = size[l + 1], n = (in + 1) * out;
            w[l] = new float[n]; g[l] = new float[n]; m[l] = new float[n]; v[l] = new float[n];
            a[l + 1] = new float[out]; d[l] = new float[out];
            double s = Math.sqrt(2.0 / in);
            for (int o = 0; o < out; o++)
                for (int i = 0; i < in; i++) w[l][o * (in + 1) + i] = (float) (r.nextGaussian() * s);
        }
    }

    public static float[] encode(String prompt) {
        float[] e = new float[TEXT];
        String[] words = prompt.toLowerCase(new Locale("tr", "TR")).split("[^\\p{L}\\p{N}]+");
        for (String word : words) {
            if (word.isEmpty()) continue;
            Random r = new Random(word.hashCode() * 2654435761L);
            for (int i = 0; i < TEXT; i++) e[i] += (float) r.nextGaussian();
        }
        double n = 0;
        for (float x : e) n += x * x;
        if (n > 0) for (int i = 0; i < TEXT; i++) e[i] *= (float) (8 / Math.sqrt(n));
        return e;
    }

    /** x ve y: -1..1. Dönen dizi: kırmızı, yeşil, mavi (0..1) */
    public float[] forward(float x, float y, float[] text) {
        float[] in = a[0];
        int k = 0;
        in[k++] = x; in[k++] = y;
        for (int f = 0; f < 5; f++) {
            double q = Math.PI * (1 << f);
            in[k++] = (float) Math.sin(q * x); in[k++] = (float) Math.cos(q * x);
            in[k++] = (float) Math.sin(q * y); in[k++] = (float) Math.cos(q * y);
        }
        System.arraycopy(text, 0, in, k, TEXT);
        for (int l = 0; l < L; l++) {
            int n = size[l];
            float[] p = a[l], W = w[l];
            for (int o = 0; o < size[l + 1]; o++) {
                int b = o * (n + 1);
                float s = W[b + n];
                for (int i = 0; i < n; i++) s += W[b + i] * p[i];
                if (l < L - 1) a[l + 1][o] = s > 0 ? s : 0.05f * s;
                else a[l + 1][o] = (float) (1 / (1 + Math.exp(-s)));
            }
        }
        return a[L];
    }

    /** Son forward için geri yayılım; hata karesini döndürür */
    public float backward(float r, float gr, float b) {
        float[] target = {r, gr, b};
        float loss = 0;
        for (int o = 0; o < 3; o++) {
            float y = a[L][o], e = y - target[o];
            loss += e * e / 3;
            d[L - 1][o] = e * y * (1 - y);
        }
        for (int l = L - 1; l >= 0; l--) {
            int n = size[l];
            if (l > 0) java.util.Arrays.fill(d[l - 1], 0);
            for (int o = 0; o < size[l + 1]; o++) {
                int base = o * (n + 1);
                float delta = d[l][o];
                for (int i = 0; i < n; i++) {
                    g[l][base + i] += delta * a[l][i];
                    if (l > 0) d[l - 1][i] += delta * w[l][base + i];
                }
                g[l][base + n] += delta;
            }
            if (l > 0) for (int i = 0; i < n; i++) if (a[l][i] <= 0) d[l - 1][i] *= 0.05f;
        }
        return loss;
    }

    /** Adam güncellemesi */
    public void step(float lr, int batch) {
        t++;
        float c = (float) (lr * Math.sqrt(1 - Math.pow(0.999, t)) / (1 - Math.pow(0.9, t)));
        for (int l = 0; l < L; l++)
            for (int i = 0; i < w[l].length; i++) {
                float q = g[l][i] / batch;
                m[l][i] = 0.9f * m[l][i] + 0.1f * q;
                v[l][i] = 0.999f * v[l][i] + 0.001f * q * q;
                w[l][i] -= c * m[l][i] / ((float) Math.sqrt(v[l][i]) + 1e-7f);
                g[l][i] = 0;
            }
    }

    public void save(File file) throws IOException {
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            o.writeInt(t);
            for (int l = 0; l < L; l++)
                for (float[] arr : new float[][]{w[l], m[l], v[l]})
                    for (float x : arr) o.writeFloat(x);
        }
        if (!tmp.renameTo(file)) throw new IOException("Model kaydedilemedi");
    }

    public void load(File file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            t = in.readInt();
            for (int l = 0; l < L; l++)
                for (float[] arr : new float[][]{w[l], m[l], v[l]})
                    for (int i = 0; i < arr.length; i++) arr[i] = in.readFloat();
        }
    }
}
