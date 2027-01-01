package cd.kasiala.connect;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;

public class Main extends Activity {
    WebView web;
    ValueCallback<Uri[]> choix;
    ServerSocket serveur;
    PermissionRequest camera;
    File dossier;
    final String code = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1000000));
    final Map<String, Integer> essais = new HashMap<String, Integer>();
    volatile long vu;

    public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        setContentView(web);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            public void onPermissionRequest(final PermissionRequest r) {
                runOnUiThread(new Runnable() { public void run() {
                    if (!"127.0.0.1".equals(r.getOrigin().getHost())) { r.deny(); return; }
                    camera = r;
                    if (checkSelfPermission("android.permission.CAMERA") == 0) accorder();
                    else requestPermissions(new String[]{"android.permission.CAMERA"}, 3);
                } });
            }
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> c, FileChooserParams p) {
                if (choix != null) choix.onReceiveValue(null);
                choix = c;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, 1);
                return true;
            }
        });
        web.setDownloadListener(new DownloadListener() {
            public void onDownloadStart(String u, String a, String d, String m, long l) {
                Uri lien = Uri.parse(u);
                String message = "Déjà dans Téléchargements/KasialaConnect";
                if (!"127.0.0.1".equals(lien.getHost())) {
                    String nom = lien.getQueryParameter("nom");
                    nom = nom == null ? "fichier" : nom.replaceAll("[/\\\\]", "_");
                    DownloadManager.Request r = new DownloadManager.Request(lien);
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "KasialaConnect/" + nom);
                    ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                    message = "Réception de " + nom;
                }
                Toast.makeText(Main.this, message, Toast.LENGTH_LONG).show();
            }
        });
        String perm = "android.permission.WRITE_EXTERNAL_STORAGE";
        if (Build.VERSION.SDK_INT >= 29 || checkSelfPermission(perm) == 0) demarrer();
        else requestPermissions(new String[]{perm}, 2);
    }

    void accorder() {
        if (camera != null) camera.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        camera = null;
    }

    public void onBackPressed() {
        String u = web.getUrl();
        if (u != null && u.startsWith("http://") && !u.startsWith("http://127.0.0.1")) web.loadUrl("http://127.0.0.1:8000");
        else super.onBackPressed();
    }

    public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        if (r == 3) {
            if (g.length > 0 && g[0] == 0) accorder();
            else if (camera != null) { camera.deny(); camera = null; }
            return;
        }
        if (g.length > 0 && g[0] == 0) demarrer();
        else web.loadData("Autorisez l'acc%C3%A8s aux fichiers puis rouvrez l'application.", "text/html; charset=utf-8", null);
    }

    protected void onActivityResult(int r, int res, Intent d) {
        if (r != 1 || choix == null) return;
        List<Uri> u = new ArrayList<Uri>();
        if (res == RESULT_OK && d != null) {
            ClipData c = d.getClipData();
            if (c != null) for (int i = 0; i < c.getItemCount(); i++) u.add(c.getItemAt(i).getUri());
            else if (d.getData() != null) u.add(d.getData());
        }
        choix.onReceiveValue(u.toArray(new Uri[0]));
        choix = null;
    }

    void demarrer() {
        dossier = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "KasialaConnect");
        if (Build.VERSION.SDK_INT == 29 || (!dossier.mkdirs() && !dossier.isDirectory())) dossier = getExternalFilesDir(null);
        try {
            serveur = new ServerSocket(8000);
        } catch (IOException e) {
            Toast.makeText(this, "Port 8000 occupé", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread() {
            public void run() {
                while (!serveur.isClosed()) {
                    try {
                        final Socket s = serveur.accept();
                        new Thread() { public void run() { traiter(s); } }.start();
                    } catch (IOException e) { return; }
                }
            }
        }.start();
        web.loadUrl("http://127.0.0.1:8000");
    }

    protected void onDestroy() {
        try { if (serveur != null) serveur.close(); } catch (IOException e) {}
        super.onDestroy();
    }

    static String ligne(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') s.append((char) c);
            if (s.length() > 8192) throw new IOException("trop long");
        }
        return s.toString();
    }

    static void entete(OutputStream o, String statut, String type, long taille, String plus) throws IOException {
        o.write(("HTTP/1.1 " + statut + "\r\nContent-Type: " + type + "\r\nContent-Length: " + taille
                + "\r\nConnection: close\r\n" + plus + "\r\n").getBytes("UTF-8"));
    }

    static void texte(OutputStream o, String statut, String type, String corps) throws IOException {
        byte[] b = corps.getBytes("UTF-8");
        entete(o, statut, type, b.length, "");
        o.write(b);
    }

    static void copier(InputStream in, OutputStream out, long reste) throws IOException {
        byte[] t = new byte[65536];
        while (reste > 0) {
            int n = in.read(t, 0, (int) Math.min(t.length, reste));
            if (n < 0) throw new EOFException();
            out.write(t, 0, n);
            reste -= n;
        }
    }

    synchronized boolean autorise(String ip, String c) {
        Integer n = essais.get(ip);
        if (n != null && n >= 5) return false;
        if (code.equals(c)) {
            if (!ip.equals("127.0.0.1")) vu = System.currentTimeMillis();
            return true;
        }
        essais.put(ip, n == null ? 1 : n + 1);
        return false;
    }

    static boolean hote(String h) {
        return "127.0.0.1:8000".equals(h) || "localhost:8000".equals(h);
    }

    synchronized File libre(String nom) {
        int p = nom.lastIndexOf('.');
        String base = p > 0 ? nom.substring(0, p) : nom, ext = p > 0 ? nom.substring(p) : "";
        File f = new File(dossier, nom);
        for (int i = 1; f.exists(); i++) f = new File(dossier, base + " (" + i + ")" + ext);
        return f;
    }

    void traiter(Socket s) {
        try {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            String[] req = ligne(in).split(" ");
            if (req.length < 2) return;
            Map<String, String> h = new HashMap<String, String>();
            for (String l = ligne(in); l.length() > 0; l = ligne(in)) {
                int p = l.indexOf(':');
                if (p > 0) h.put(l.substring(0, p).toLowerCase(Locale.US), l.substring(p + 1).trim());
            }
            Uri u = Uri.parse("http://x" + req[1]);
            String chemin = u.getPath(), ip = s.getInetAddress().getHostAddress(), o = h.get("origin");
            boolean post = req[0].equals("POST");
            boolean local = ip.equals("127.0.0.1") && hote(h.get("host")) && (o == null || hote(o.replace("http://", "")));
            if (chemin.equals("/")) {
                InputStream page = getAssets().open("page.html");
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] t = new byte[8192];
                for (int n; (n = page.read(t)) > 0; ) b.write(t, 0, n);
                page.close();
                entete(out, "200 OK", "text/html; charset=utf-8", b.size(), "");
                b.writeTo(out);
            } else if (chemin.equals("/infos") && local) {
                JSONArray a = new JSONArray();
                for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
                    for (InetAddress i : Collections.list(n.getInetAddresses()))
                        if (i instanceof Inet4Address && i.isSiteLocalAddress() && !n.getName().startsWith("rmnet"))
                            a.put("http://" + i.getHostAddress() + ":8000");
                texte(out, "200 OK", "application/json", new JSONObject().put("code", code).put("adresses", a).toString());
            } else if (chemin.equals("/ouvrir") && post && local) {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
                texte(out, "200 OK", "text/plain", "");
            } else if (chemin.equals("/quitter") && post && local) {
                texte(out, "200 OK", "text/plain", "");
                out.flush();
                finish();
            } else if (chemin.equals("/infos") || !autorise(ip, u.getQueryParameter("code"))) {
                texte(out, "403 Forbidden", "text/plain", "");
            } else if (chemin.equals("/liste")) {
                File[] fs = dossier.listFiles();
                if (fs == null) fs = new File[0];
                Arrays.sort(fs, new Comparator<File>() {
                    public int compare(File x, File y) { return Long.valueOf(y.lastModified()).compareTo(x.lastModified()); }
                });
                JSONArray a = new JSONArray();
                for (File f : fs)
                    if (f.isFile() && !f.getName().endsWith(".part")) a.put(new JSONArray().put(f.getName()).put(f.length()));
                texte(out, "200 OK", "application/json", new JSONObject().put("fichiers", a)
                        .put("iphone", System.currentTimeMillis() - vu < 10000).toString());
            } else {
                String nom = u.getQueryParameter("nom");
                nom = nom == null ? "" : nom.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").trim();
                if (nom.length() > 80) nom = nom.substring(nom.length() - 80);
                if (nom.length() == 0 || nom.equals(".") || nom.equals("..")) nom = "fichier";
                File f = new File(dossier, nom);
                if (chemin.equals("/fichier") && f.isFile()) {
                    entete(out, "200 OK", "application/octet-stream", f.length(),
                            "Content-Disposition: attachment; filename*=UTF-8''" + Uri.encode(nom) + "\r\n");
                    InputStream fi = new FileInputStream(f);
                    try { copier(fi, out, f.length()); } finally { fi.close(); }
                } else if (chemin.equals("/envoi") && post) {
                    File tmp = File.createTempFile("envoi", ".part", dossier);
                    try {
                        OutputStream fo = new FileOutputStream(tmp);
                        try { copier(in, fo, Long.parseLong(h.get("content-length"))); } finally { fo.close(); }
                        if (!tmp.renameTo(libre(nom))) throw new IOException("renommage");
                    } finally { tmp.delete(); }
                    texte(out, "200 OK", "text/plain", "");
                } else texte(out, "404 Not Found", "text/plain", "");
            }
            out.flush();
        } catch (Exception e) {
        } finally {
            try { s.close(); } catch (IOException e) {}
        }
    }
}
