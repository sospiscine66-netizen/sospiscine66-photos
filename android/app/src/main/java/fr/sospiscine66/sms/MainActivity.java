package fr.sospiscine66.sms;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.telephony.SmsManager;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    static final String[] TPL_NAMES = {"Concours", "Entretien", "Hivernage", "Merci"};
    static final String[] TPLS = {
        "Bonjour {prenom}, SOS Piscine 66 organise un concours ! Tentez votre chance sur notre page Facebook et Instagram. Bonne chance !",
        "Bonjour {prenom}, c'est SOS Piscine 66. La saison approche : souhaitez-vous programmer la remise en route de votre piscine ? Répondez à ce SMS pour fixer un rendez-vous.",
        "Bonjour {prenom}, c'est SOS Piscine 66. Pensez à l'hivernage de votre piscine ! Nous avons encore des créneaux disponibles, répondez à ce SMS pour réserver.",
        "Bonjour {prenom}, merci pour votre confiance ! Toute l'équipe SOS Piscine 66 vous souhaite de bonnes fêtes."
    };
    static final String STOP_TXT = "\nRépondez STOP pour ne plus recevoir nos SMS.";
    static final String ACTION_SENT = "fr.sospiscine66.sms.SENT";
    static final int BLUE = 0xFF0B5F8F, YELLOW = 0xFFFFCC1A, GREY = 0xFF4D6878, GREEN = 0xFF137A4B, RED = 0xFFB3261E;
    static final long PAUSE_MS = 3000;      // pause entre deux SMS
    static final long TIMEOUT_MS = 40000;   // délai max d'attente de la confirmation d'envoi

    static class Contact {
        String name, tel, status = "";
        boolean mobile, on;
        int color = GREY;
    }

    final List<Contact> all = new ArrayList<>();
    final List<Contact> shown = new ArrayList<>();
    final Handler h = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;
    EditText body, search;
    CheckBox stop;
    TextView count, chars, status;
    Button send;
    ListView list;
    Adapter adapter;

    List<Contact> queue;
    int idx, pending, ok, fail;
    boolean sending, partFailed;
    final Runnable timeout = () -> finishOne(false, "pas de confirmation du réseau");

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("sms", MODE_PRIVATE);
        buildUi();
        IntentFilter f = new IntentFilter(ACTION_SENT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(rx, f);
        askPermissions();
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        try { unregisterReceiver(rx); } catch (Exception ignored) {}
        super.onDestroy();
    }

    // ---------- Interface ----------

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText("SMS clients");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(BLUE);
        root.addView(title);

        root.addView(label("Message  ({prenom} = prénom du contact)"));
        body = new EditText(this);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.setMinLines(3);
        body.setMaxLines(5);
        body.setGravity(Gravity.TOP);
        body.setText(prefs.getString("body", TPLS[0]));
        root.addView(body);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout tpl = new LinearLayout(this);
        for (int i = 0; i < TPLS.length; i++) {
            final int k = i;
            Button b = new Button(this);
            b.setText(TPL_NAMES[i]);
            b.setAllCaps(false);
            b.setOnClickListener(v -> body.setText(TPLS[k]));
            tpl.addView(b);
        }
        hs.addView(tpl);
        root.addView(hs);

        stop = new CheckBox(this);
        stop.setText("Ajouter « Répondez STOP pour ne plus recevoir nos SMS »");
        stop.setChecked(prefs.getBoolean("stop", true));
        root.addView(stop);

        chars = new TextView(this);
        chars.setTextColor(GREY);
        root.addView(chars);

        LinearLayout sr = new LinearLayout(this);
        sr.setGravity(Gravity.CENTER_VERTICAL);
        search = new EditText(this);
        search.setHint("Rechercher un contact");
        search.setSingleLine(true);
        sr.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button allB = new Button(this);
        allB.setText("Tous");
        allB.setAllCaps(false);
        allB.setOnClickListener(v -> setShown(true));
        Button noneB = new Button(this);
        noneB.setText("Aucun");
        noneB.setAllCaps(false);
        noneB.setOnClickListener(v -> setShown(false));
        sr.addView(allB);
        sr.addView(noneB);
        root.addView(sr);

        count = new TextView(this);
        count.setTextColor(GREY);
        root.addView(count);

        list = new ListView(this);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (sending) return;
            Contact c = shown.get(pos);
            c.on = !c.on;
            saveSelection();
            refresh();
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, dp(6), 0, dp(6));
        root.addView(status);

        send = new Button(this);
        send.setText("Envoyer");
        send.setTextSize(18);
        send.setAllCaps(false);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        send.setBackgroundTintList(ColorStateList.valueOf(YELLOW));
        send.setMinHeight(dp(56));
        send.setOnClickListener(v -> { if (sending) stopSending(false); else confirm(); });
        root.addView(send);

        setContentView(root);

        TextWatcher w = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable e) { savePrefs(); refresh(); }
        };
        body.addTextChangedListener(w);
        search.addTextChangedListener(w);
        stop.setOnCheckedChangeListener((b, on) -> { savePrefs(); refresh(); });
        refresh();
    }

    TextView label(String t) {
        TextView l = new TextView(this);
        l.setText(t);
        l.setTypeface(Typeface.DEFAULT_BOLD);
        l.setPadding(0, dp(10), 0, 0);
        return l;
    }

    class Adapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View v, ViewGroup parent) {
            LinearLayout row;
            if (v == null) {
                row = new LinearLayout(MainActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(6), 0, dp(6));
                CheckBox cb = new CheckBox(MainActivity.this);
                cb.setClickable(false);
                cb.setFocusable(false);
                row.addView(cb);
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView n = new TextView(MainActivity.this);
                n.setTextSize(16);
                TextView s = new TextView(MainActivity.this);
                s.setTextSize(13);
                col.addView(n);
                col.addView(s);
                row.addView(col);
            } else row = (LinearLayout) v;
            Contact c = shown.get(i);
            ((CheckBox) row.getChildAt(0)).setChecked(c.on);
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            ((TextView) col.getChildAt(0)).setText(c.name.isEmpty() ? "Sans nom" : c.name);
            TextView s = (TextView) col.getChildAt(1);
            String sub = pretty(c.tel) + (c.mobile ? "" : " · fixe ?") + (c.status.isEmpty() ? "" : "   " + c.status);
            s.setText(sub);
            s.setTextColor(c.color);
            return row;
        }
    }

    void refresh() {
        String q = fold(search.getText().toString());
        String qd = q.replaceAll("[^0-9]", "");
        shown.clear();
        int sel = 0;
        for (Contact c : all) {
            if (c.on) sel++;
            if (q.isEmpty() || fold(c.name).contains(q) || (!qd.isEmpty() && pretty(c.tel).replace(" ", "").contains(qd)))
                shown.add(c);
        }
        adapter.notifyDataSetChanged();
        count.setText(all.isEmpty() ? "Aucun contact avec numéro" : sel + " sélectionné" + (sel > 1 ? "s" : "") + " sur " + all.size());
        String t = text(null);
        int n = smsManager().divideMessage(t).size();
        chars.setText(t.length() + " caractères · " + n + " SMS par contact");
        if (!sending && queue == null) status.setText("");
    }

    void setShown(boolean on) {
        if (sending) return;
        for (Contact c : shown) c.on = on;
        saveSelection();
        refresh();
    }

    void savePrefs() {
        prefs.edit().putString("body", body.getText().toString()).putBoolean("stop", stop.isChecked()).apply();
    }

    void saveSelection() {
        Set<String> s = new HashSet<>();
        for (Contact c : all) if (c.on) s.add(c.tel);
        prefs.edit().putStringSet("sel", s).apply();
    }

    // ---------- Contacts ----------

    void askPermissions() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            loadContacts();
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS}, 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) loadContacts();
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            new AlertDialog.Builder(this)
                .setTitle("Autorisations nécessaires")
                .setMessage("L'appli a besoin d'accéder à vos contacts et d'envoyer des SMS.\n\n"
                    + "Si Android refuse (« paramètre restreint »), ouvrez Paramètres > Applis > SMS clients, "
                    + "touchez ⋮ en haut à droite puis « Autoriser les paramètres restreints », et réessayez.")
                .setPositiveButton("Réessayer", (d, w) -> askPermissions())
                .setNegativeButton("Fermer", null)
                .show();
        }
    }

    void loadContacts() {
        new Thread(() -> {
            Map<Long, Contact> byId = new LinkedHashMap<>();
            Set<String> sel = prefs.getStringSet("sel", new HashSet<>());
            try (Cursor cur = getContentResolver().query(Phone.CONTENT_URI,
                    new String[]{Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE},
                    null, null, Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC")) {
                while (cur != null && cur.moveToNext()) {
                    long id = cur.getLong(0);
                    String name = cur.getString(1) == null ? "" : cur.getString(1).trim();
                    String tel = norm(cur.getString(2));
                    if (tel.replace("+", "").length() < 8) continue;
                    boolean mobile = cur.getInt(3) == Phone.TYPE_MOBILE || frMobile(tel);
                    Contact ex = byId.get(id);
                    if (ex == null) {
                        Contact c = new Contact();
                        c.name = name; c.tel = tel; c.mobile = mobile;
                        byId.put(id, c);
                    } else if (!ex.mobile && mobile) {
                        ex.tel = tel; ex.mobile = true;
                    }
                }
            } catch (Exception e) {
                runOnUiThread(() -> toast("Impossible de lire les contacts."));
            }
            List<Contact> res = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Contact c : byId.values()) {
                if (!seen.add(c.tel)) continue;
                c.on = sel.contains(c.tel);
                res.add(c);
            }
            runOnUiThread(() -> { all.clear(); all.addAll(res); refresh(); });
        }).start();
    }

    static String norm(String t) {
        String n = t == null ? "" : t.replaceAll("[^0-9+]", "");
        if (n.startsWith("00")) n = "+" + n.substring(2);
        if (n.matches("0[1-9][0-9]{8}")) n = "+33" + n.substring(1);
        return n;
    }

    static boolean frMobile(String n) { return n.matches("\\+33[67][0-9]{8}"); }

    static String pretty(String n) {
        if (n.matches("\\+33[0-9]{9}")) {
            String d = "0" + n.substring(3);
            return d.substring(0, 2) + " " + d.substring(2, 4) + " " + d.substring(4, 6) + " " + d.substring(6, 8) + " " + d.substring(8);
        }
        return n;
    }

    static String fold(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.FRENCH).trim();
    }

    // ---------- Envoi ----------

    String text(Contact c) {
        String first = "";
        if (c != null && !c.name.isEmpty()) first = c.name.split("\\s+")[0];
        if (c == null) first = "Marie";
        String t = body.getText().toString().replaceAll("(?i)\\{prenom\\}", java.util.regex.Matcher.quoteReplacement(first)).replace(" ,", ",");
        if (stop.isChecked()) t += STOP_TXT;
        return t.trim();
    }

    SmsManager smsManager() {
        if (Build.VERSION.SDK_INT >= 31) {
            SmsManager m = getSystemService(SmsManager.class);
            if (m != null) return m;
        }
        return SmsManager.getDefault();
    }

    void confirm() {
        List<Contact> sel = new ArrayList<>();
        for (Contact c : all) if (c.on) sel.add(c);
        if (sel.isEmpty()) { toast("Cochez au moins un contact."); return; }
        if (body.getText().toString().trim().isEmpty()) { toast("Écrivez votre message."); return; }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return; }
        int n = sel.size();
        new AlertDialog.Builder(this)
            .setTitle("Envoyer " + n + " SMS ?")
            .setMessage("Exemple pour " + (sel.get(0).name.isEmpty() ? pretty(sel.get(0).tel) : sel.get(0).name) + " :\n\n"
                + text(sel.get(0)) + "\n\nLes SMS partent un par un depuis votre forfait (environ "
                + Math.max(1, n * (PAUSE_MS / 1000 + 2) / 60) + " min). Laissez l'appli ouverte pendant l'envoi.")
            .setPositiveButton("Envoyer", (d, w) -> start(sel))
            .setNegativeButton("Annuler", null)
            .show();
    }

    void start(List<Contact> sel) {
        queue = sel;
        idx = 0; ok = 0; fail = 0;
        for (Contact c : all) { c.status = ""; c.color = GREY; }
        sending = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        body.setEnabled(false);
        send.setText("Arrêter l'envoi");
        send.setBackgroundTintList(ColorStateList.valueOf(0xFFDDDDDD));
        sendNext();
    }

    void sendNext() {
        if (!sending) return;
        if (idx >= queue.size()) { stopSending(true); return; }
        Contact c = queue.get(idx);
        c.status = "envoi…";
        c.color = BLUE;
        updateStatus();
        try {
            SmsManager sm = smsManager();
            ArrayList<String> parts = sm.divideMessage(text(c));
            Intent it = new Intent(ACTION_SENT).setPackage(getPackageName()).putExtra("i", idx);
            PendingIntent pi = PendingIntent.getBroadcast(this, idx, it,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            ArrayList<PendingIntent> pis = new ArrayList<>();
            for (int k = 0; k < parts.size(); k++) pis.add(pi);
            pending = parts.size();
            partFailed = false;
            h.postDelayed(timeout, TIMEOUT_MS);
            sm.sendMultipartTextMessage(c.tel, null, parts, pis, null);
        } catch (Exception e) {
            finishOne(false, "erreur : " + e.getClass().getSimpleName());
        }
    }

    final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent i) {
            if (!sending || i.getIntExtra("i", -1) != idx) return;
            int rc = getResultCode();
            if (rc != Activity.RESULT_OK) partFailed = true;
            if (--pending <= 0) finishOne(!partFailed, partFailed ? reason(rc) : null);
        }
    };

    static String reason(int rc) {
        switch (rc) {
            case SmsManager.RESULT_ERROR_NO_SERVICE: return "pas de réseau";
            case SmsManager.RESULT_ERROR_RADIO_OFF: return "mode avion ?";
            case SmsManager.RESULT_ERROR_NULL_PDU: return "message invalide";
            default: return "refusé par le réseau (code " + rc + ")";
        }
    }

    void finishOne(boolean success, String why) {
        h.removeCallbacks(timeout);
        if (!sending || idx >= queue.size()) return;
        Contact c = queue.get(idx);
        if (success) { ok++; c.status = "✓ envoyé"; c.color = GREEN; }
        else { fail++; c.status = "✗ " + why; c.color = RED; }
        idx++;
        updateStatus();
        if (sending) h.postDelayed(this::sendNext, idx < queue.size() ? PAUSE_MS : 0);
    }

    void updateStatus() {
        adapter.notifyDataSetChanged();
        status.setTextColor(fail > 0 ? RED : BLUE);
        status.setText((sending ? "Envoi en cours : " : "") + (ok + fail) + " / " + queue.size() + " traités · "
            + ok + " envoyé" + (ok > 1 ? "s" : "") + (fail > 0 ? " · " + fail + " échec" + (fail > 1 ? "s" : "") : ""));
    }

    void stopSending(boolean done) {
        sending = false;
        h.removeCallbacksAndMessages(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        body.setEnabled(true);
        send.setText("Envoyer");
        send.setBackgroundTintList(ColorStateList.valueOf(YELLOW));
        updateStatus();
        new AlertDialog.Builder(this)
            .setTitle(done ? "Envoi terminé" : "Envoi arrêté")
            .setMessage(ok + " SMS envoyé" + (ok > 1 ? "s" : "") + (fail > 0 ? "\n" + fail + " échec" + (fail > 1 ? "s" : "") + " (en rouge dans la liste)" : "")
                + (done ? "" : "\n" + (queue.size() - ok - fail) + " non envoyé" + (queue.size() - ok - fail > 1 ? "s" : "")))
            .setPositiveButton("OK", null)
            .show();
    }

    void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }
}
