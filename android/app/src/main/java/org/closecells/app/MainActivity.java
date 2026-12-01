package org.closecells.app;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.view.View;
import android.widget.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final String STORE="closecells.local.v1", AES="closecells.storage.v1", ID="closecells.identity.v1";
    private SharedPreferences prefs;
    private JSONObject profile;
    private LinearLayout root;
    private KeyStore keys() throws Exception {
        KeyStore k=KeyStore.getInstance("AndroidKeyStore"); k.load(null); return k;
    }
    private SecretKey storageKey(boolean create) throws Exception {
        KeyStore k=keys();
        if (!k.containsAlias(AES)) {
            if (!create) throw new IllegalStateException("Missing storage key");
            KeyGenerator g=KeyGenerator.getInstance("AES","AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(AES,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            g.generateKey();
        }
        return (SecretKey)keys().getKey(AES,null);
    }
    private void identity(boolean create) throws Exception {
        if (keys().containsAlias(ID)) return;
        if (!create) throw new IllegalStateException("Missing identity key");
        KeyPairGenerator g=KeyPairGenerator.getInstance("EC","AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder(ID,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build());
        g.generateKeyPair();
    }
    private JSONObject load() throws Exception {
        if (!prefs.contains("record")) return null;
        identity(false);
        JSONObject envelope=new JSONObject(prefs.getString("record",""));
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,storageKey(false),new GCMParameterSpec(128,Base64.decode(envelope.getString("iv"),Base64.NO_WRAP)));
        c.updateAAD(STORE.getBytes(StandardCharsets.UTF_8));
        return new JSONObject(new String(c.doFinal(Base64.decode(envelope.getString("body"),Base64.NO_WRAP)),StandardCharsets.UTF_8));
    }
    private void save(JSONObject value) throws Exception {
        boolean fresh=!prefs.contains("record");
        identity(fresh);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,storageKey(fresh));
        c.updateAAD(STORE.getBytes(StandardCharsets.UTF_8));
        JSONObject e=new JSONObject();
        e.put("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP));
        e.put("body",Base64.encodeToString(c.doFinal(value.toString().getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP));
        if(!prefs.edit().putString("record",e.toString()).commit()) throw new IllegalStateException("Write failed");
        profile=value;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences(STORE,MODE_PRIVATE);
        try { profile=load(); render(); } catch(Exception e) { blocked(); }
    }
    private void layout() {
        ScrollView scroll=new ScrollView(this);
        root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(24*getResources().getDisplayMetrics().density); root.setPadding(p,p*2,p,p);
        root.setBackgroundColor(Color.rgb(246,248,250)); scroll.addView(root); setContentView(scroll);
        label("CloseCells",32); label("0.01 • Yerel geliştirme prototipi",14);
    }
    private void label(String s,int size) { TextView v=new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(Color.rgb(25,45,58)); v.setPadding(0,12,0,12); root.addView(v); }
    private void button(String s,View.OnClickListener listener) { Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setOnClickListener(listener); root.addView(b); }
    private EditText input(String hint) { EditText e=new EditText(this); e.setHint(hint); e.setSingleLine(true); e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(60)}); root.addView(e); return e; }
    private void blocked() { layout(); label("Yerel güvenli kayıt açılamadı. Mevcut veriler silinmedi.",18); }
    private void render() {
        layout();
        if(profile==null) {
            label("Profil oluştur",22); EditText name=input("Görünen ad (test adı)");
            button("Profili kaydet",v->{String n=name.getText().toString().trim(); if(n.isEmpty()){name.setError("Ad girin");return;}
                try { JSONObject p=new JSONObject(); p.put("schema",1);p.put("deviceId",UUID.randomUUID().toString().toLowerCase(java.util.Locale.ROOT));p.put("displayName",n);save(p);render(); } catch(Exception e){blocked();}});
            return;
        }
        label("Merhaba, "+profile.optString("displayName"),22); label("Cihaz kimliği: "+profile.optString("deviceId"),13);
        if(profile.has("familyId")) {label("Yerel aile taslağı: "+profile.optString("familyName"),18);label("Henüz doğrulanmış aile üyeliği veya ağ bağlantısı yok.",15);}
        else {
            EditText family=input("Aile adı (test)");
            button("Aile oluştur — yerel taslak",v->{String n=family.getText().toString().trim();if(n.isEmpty()){family.setError("Aile adı girin");return;}
                try{JSONObject p=new JSONObject(profile.toString());p.put("familyId",UUID.randomUUID().toString().toLowerCase(java.util.Locale.ROOT));p.put("familyName",n);save(p);render();}catch(Exception e){blocked();}});
        }
        button("Aileye katıl",v->new android.app.AlertDialog.Builder(this).setTitle("Davet ve onay").setMessage("QR doğrulaması ve yönetici onayı henüz etkin değil. Bu sürüm üyelik oluşturmaz.").setPositiveButton("Tamam",null).show());
        label("Mesajlaşma ve çağrı: sonraki sürümler",14);
    }
}
