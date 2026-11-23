#!/usr/bin/env bash
# Build + install + run a WSM black-box loopback test.
# Loads Samsung's libwsm2.so (ARM64, from Accessory Service) and runs a full
# WSM Client<->Server authentication handshake in one process, then checks that
# both sides derive the same session key. Proves the blob can be driven as a
# black box with device addresses we choose. No watch required.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../env.sh"
need_samsung_apk
ANDROID_JAR="$JAR"
APK_SRC="$SAMSUNG_ACCESSORY_APK"
PKG=com.example.wsmtest

rm -rf "$HERE/build"; mkdir -p "$HERE/build/src/com/sec/android/WSM" \
  "$HERE/build/src/com/example/wsmtest" "$HERE/build/lib/arm64-v8a" "$HERE/build/out"
SRC="$HERE/build/src"; LIB="$HERE/build/lib/arm64-v8a"

# --- extract Samsung's ARM64 WSM libs from Accessory Service ---
TMPX="$HERE/build/apkx"; mkdir -p "$TMPX"
( cd "$TMPX" && unzip -qo "$APK_SRC" 'lib/arm64-v8a/libwsm2.so' 'lib/arm64-v8a/libwsm2_jni.so' )
cp "$TMPX/lib/arm64-v8a/libwsm2.so" "$TMPX/lib/arm64-v8a/libwsm2_jni.so" "$LIB/"
echo "libs: $(ls -1 $LIB | tr '\n' ' ')"

# --- recreated com.sec.android.WSM interop classes (JNI declarations must match) ---
cat > "$SRC/com/sec/android/WSM/WSMException.java" <<'J'
package com.sec.android.WSM;
public class WSMException extends RuntimeException {
    public WSMException(){} public WSMException(String s){super(s);}
}
J

cat > "$SRC/com/sec/android/WSM/AuthPacket.java" <<'J'
package com.sec.android.WSM;
public class AuthPacket {
    private byte[] content; private int length; private byte type; private byte version;
    public AuthPacket(byte[] p){ setPayload(p); }
    public int getLength(){ return length; }
    public byte getType(){ return type; }
    public byte getVersion(){ return version; }
    public byte[] getPayload(){
        byte[] b = new byte[length];
        b[0]=version; b[1]=type; b[2]=(byte)length;
        System.arraycopy(content,0,b,3,length-3);
        return b;
    }
    public void setPayload(byte[] b){
        if ((b.length & 255) <= 3) throw new WSMException("payload too short");
        version=b[0]; type=b[1]; length=b[2]&255;
        if (length<=3 || length!=b.length) throw new WSMException("bad length hdr "+length+" vs "+b.length);
        content=new byte[length-3];
        System.arraycopy(b,3,content,0,length-3);
    }
}
J

cat > "$SRC/com/sec/android/WSM/CommonNative.java" <<'J'
package com.sec.android.WSM;
class CommonNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native int getCurrentProtocolVersion();
    public native boolean isDaemonReachable();
    public native int setProtocolVersion(int v);
}
J
cat > "$SRC/com/sec/android/WSM/Common.java" <<'J'
package com.sec.android.WSM;
public class Common {
    private static CommonNative i = new CommonNative();
    public static int get_current_protocol_version(){ return i.getCurrentProtocolVersion(); }
    public static boolean is_daemon_reachable(){ return i.isDaemonReachable(); }
    public static int set_protocol_version(int v){ return i.setProtocolVersion(v); }
}
J

cat > "$SRC/com/sec/android/WSM/ClientNative.java" <<'J'
package com.sec.android.WSM;
class ClientNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native long init(String s, String c);
    public native long init(String s, String c, int v);     // force long-name JNI mangling
    public native int generateCommitment(long id, byte[] out);
    public native int checkAndGenerateServerChallenge(long id, byte[] in, byte[] out);
    public native int checkClientResponse(long id, byte[] in);
    public native int generateConfirmMessage(long id, StringBuilder sb);
    public native int getWSMEncKey(long id, byte[] out);
    public native int getESAPKey(long id, byte[] out);
    public native int destroy(long id);
}
J
cat > "$SRC/com/sec/android/WSM/ServerNative.java" <<'J'
package com.sec.android.WSM;
class ServerNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native long init(String s, String c);
    public native long init(String s, String c, int v);
    public native int generateClientChallenge(long id, byte[] buf);
    public native int checkAndGenerateClientResponse(long id, byte[] in, byte[] out);
    public native int generateConfirmMessage(long id, StringBuilder sb);
    public native int getWSMEncKey(long id, byte[] out);
    public native int getESAPKey(long id, byte[] out);
    public native int destroy(long id);
}
J

cat > "$SRC/com/sec/android/WSM/Client.java" <<'J'
package com.sec.android.WSM;
public class Client {
    private ClientNative cn = new ClientNative(); private long id;
    public Client(String serverID, String clientID){
        id = cn.init(serverID, clientID);
        if (id <= 0) throw new WSMException("Client.init rc="+id);
    }
    private int ver(){ return Common.get_current_protocol_version(); }
    public AuthPacket generateCommitment(){
        byte[] b = new byte[67];
        int rc = cn.generateCommitment(id, b);
        if (rc <= 0) throw new WSMException("generateCommitment rc="+rc);
        return new AuthPacket(b);
    }
    public AuthPacket checkAndGenerateServerChallenge(AuthPacket clientChallenge){
        int n = (ver()==1)?102:200;
        byte[] out = new byte[n];
        int rc = cn.checkAndGenerateServerChallenge(id, clientChallenge.getPayload(), out);
        if (rc <= 0) throw new WSMException("checkAndGenerateServerChallenge rc="+rc);
        return new AuthPacket(out);
    }
    public void checkClientResponse(AuthPacket clientResponse){
        int rc = cn.checkClientResponse(id, clientResponse.getPayload());
        if (rc == -1) throw new WSMException("checkClientResponse: HMAC mismatch (auth failed)");
        if (rc <= 0) throw new WSMException("checkClientResponse rc="+rc);
    }
    public String generateConfirmMessage(){ StringBuilder sb=new StringBuilder(); int rc=cn.generateConfirmMessage(id,sb); if(rc<=0) throw new WSMException("generateConfirmMessage rc="+rc); return sb.toString(); }
    public byte[] getWSMEncKey(){ byte[] b=new byte[64]; int rc=cn.getWSMEncKey(id,b); if(rc<=0) throw new WSMException("getWSMEncKey rc="+rc); return b; }
    public byte[] getESAPKey(){ byte[] b=new byte[96]; int rc=cn.getESAPKey(id,b); if(rc<=0) throw new WSMException("getESAPKey rc="+rc); return b; }
    public long getID(){ return id; }
    public void destroy(){ cn.destroy(id); }
}
J
cat > "$SRC/com/sec/android/WSM/Server.java" <<'J'
package com.sec.android.WSM;
public class Server {
    private ServerNative sn = new ServerNative(); private long id;
    public Server(String serverID, String clientID){
        id = sn.init(serverID, clientID);
        if (id <= 0) throw new WSMException("Server.init rc="+id);
    }
    private int ver(){ return Common.get_current_protocol_version(); }
    // buf must be sized to the challenge output (136 for v2) and contain the commitment at front
    public AuthPacket generateClientChallenge(byte[] buf){
        int rc = sn.generateClientChallenge(id, buf);
        if (rc <= 0) throw new WSMException("generateClientChallenge rc="+rc);
        return new AuthPacket(buf);
    }
    public AuthPacket checkAndGenerateClientResponse(AuthPacket serverChallenge){
        int n = (ver()==1)?35:67;
        byte[] out = new byte[n];
        int rc = sn.checkAndGenerateClientResponse(id, serverChallenge.getPayload(), out);
        if (rc <= 0) throw new WSMException("checkAndGenerateClientResponse rc="+rc);
        return new AuthPacket(out);
    }
    public String generateConfirmMessage(){ StringBuilder sb=new StringBuilder(); int rc=sn.generateConfirmMessage(id,sb); if(rc<=0) throw new WSMException("generateConfirmMessage rc="+rc); return sb.toString(); }
    public byte[] getWSMEncKey(){ byte[] b=new byte[64]; int rc=sn.getWSMEncKey(id,b); if(rc<=0) throw new WSMException("getWSMEncKey rc="+rc); return b; }
    public byte[] getESAPKey(){ byte[] b=new byte[96]; int rc=sn.getESAPKey(id,b); if(rc<=0) throw new WSMException("getESAPKey rc="+rc); return b; }
    public long getID(){ return id; }
    public void destroy(){ sn.destroy(id); }
}
J

# --- AppCipher: in-blob data encryption using the established session key ---
cat > "$SRC/com/sec/android/WSM/AppCipherNative.java" <<'J'
package com.sec.android.WSM;
class AppCipherNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native long createAppKey(long wsmId, int providerId, int[] consumerIds, int n);
    public native long encrypt(long appId, byte[] buf, long off, long len);
    public native long decrypt(long appId, byte[] buf, long off, long len);
    public native int destroyAppKey(long appId);
}
J
cat > "$SRC/com/sec/android/WSM/AppCipher.java" <<'J'
package com.sec.android.WSM;
public class AppCipher {
    private AppCipherNative an = new AppCipherNative(); private long appID;
    private void create(long wsmId, long provider, long[] consumers){
        int[] c=new int[consumers.length]; for(int i=0;i<consumers.length;i++) c[i]=(int)consumers[i];
        appID = an.createAppKey(wsmId, (int)provider, c, consumers.length);
        if (appID <= 0) throw new WSMException("createAppKey rc="+appID);
    }
    public AppCipher(Client client, long provider, long[] consumers){ create(client.getID(), provider, consumers); }
    public AppCipher(Server server, long provider, long[] consumers){ create(server.getID(), provider, consumers); }
    public int encrypt(byte[] buf, int off, int len){ int r=(int)an.encrypt(appID,buf,off,len); if(r<=0) throw new WSMException("encrypt rc="+r); return r; }
    public int decrypt(byte[] buf, int off, int len){ int r=(int)an.decrypt(appID,buf,off,len); if(r<=0) throw new WSMException("decrypt rc="+r); return r; }
    public void destroy(){ an.destroyAppKey(appID); }
}
J

# --- file-based channel shared by the two app processes ---
cat > "$SRC/com/example/wsmtest/Chan.java" <<'J'
package com.example.wsmtest;
import java.io.*;
public class Chan {
    static File dir(){ File d=new File("/data/data/com.example.wsmtest/files/wsmchan"); d.mkdirs(); return d; }
    public static void send(String name, byte[] data){
        try { File tmp=new File(dir(),name+".tmp"); FileOutputStream f=new FileOutputStream(tmp);
              f.write(data); f.close(); tmp.renameTo(new File(dir(),name));
        } catch(Exception e){ throw new RuntimeException(e); }
    }
    public static byte[] recv(String name, int timeoutMs){
        File f=new File(dir(),name); long end=System.currentTimeMillis()+timeoutMs;
        while(System.currentTimeMillis()<end){
            if(f.exists()){ try{ Thread.sleep(20);
                FileInputStream in=new FileInputStream(f); ByteArrayOutputStream b=new ByteArrayOutputStream();
                byte[] buf=new byte[4096]; int n; while((n=in.read(buf))>0) b.write(buf,0,n); in.close();
                f.delete(); return b.toByteArray();
            }catch(Exception e){ throw new RuntimeException(e);} }
            try{ Thread.sleep(50);}catch(Exception e){}
        }
        throw new RuntimeException("timeout waiting for "+name);
    }
    public static void clear(){ File d=dir(); File[] fs=d.listFiles(); if(fs!=null) for(File x:fs) x.delete(); }
}
J

# --- CLIENT process (the phone side): MainActivity ---
cat > "$SRC/com/example/wsmtest/MainActivity.java" <<'J'
package com.example.wsmtest;
import android.app.Activity; import android.content.Intent; import android.os.Bundle; import android.util.Log;
import com.sec.android.WSM.*;
public class MainActivity extends Activity {
    static final String T="WSMTEST";
    static final String SERVER="34:14:5F:00:11:22", CLIENT="AA:BB:CC:DD:EE:FF";
    static String hex(byte[] b){ StringBuilder s=new StringBuilder(); for(byte x:b) s.append(String.format("%02x",x)); return s.toString(); }
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        Chan.clear();
        startService(new Intent(this, ServerService.class));   // launches :srv process
        new Thread(this::runClient).start();
    }
    void runClient(){
        try {
            Log.i(T,"[client] proc pid="+android.os.Process.myPid()+" daemon="+Common.is_daemon_reachable());
            Common.set_protocol_version(2);
            Client client=new Client(SERVER, CLIENT);
            Log.i(T,"[client] init OK");
            // 1 AUTHINIT
            byte[] commit=client.generateCommitment().getPayload();
            Log.i(T,"[client] 1 commitment("+commit.length+"b)");
            Chan.send("m1", commit);
            // 2<- client challenge ; 3-> server challenge
            byte[] m2=Chan.recv("m2",10000);
            AuthPacket serverChallenge=client.checkAndGenerateServerChallenge(new AuthPacket(m2));
            Log.i(T,"[client] 3 serverChallenge("+serverChallenge.getLength()+"b)");
            Chan.send("m3", serverChallenge.getPayload());
            // 4<- client response ; verify
            byte[] m4=Chan.recv("m4",10000);
            client.checkClientResponse(new AuthPacket(m4));
            Log.i(T,"[client] 5 checkClientResponse OK -> mutual auth complete");
            try { String cm=client.generateConfirmMessage(); Log.i(T,"[client] confirmMsg="+cm); }
            catch(Throwable e){ Log.w(T,"[client] generateConfirmMessage: "+e); }
            byte[] kc=null; try { kc=client.getESAPKey(); } catch(Throwable e){ Log.w(T,"[client] getESAPKey (export disabled w/o daemon): "+e); }
            byte[] encc=null; try { encc=client.getWSMEncKey(); } catch(Throwable e){ Log.w(T,"[client] getWSMEncKey (export disabled w/o daemon): "+e); }
            if(encc!=null) Log.i(T,"[client] WSMEncKey="+hex(encc));
            if(kc!=null) Log.i(T,"[client] ESAPKey="+hex(kc));
            // --- data channel: encrypt a message with the session key, send to server ---
            try {
                AppCipher cc = new AppCipher(client, 1L, new long[]{2L});
                byte[] msg = "hello-from-client".getBytes();
                byte[] buf = new byte[msg.length+128]; System.arraycopy(msg,0,buf,0,msg.length);
                int clen = cc.encrypt(buf, 0, msg.length);
                byte[] ct = java.util.Arrays.copyOf(buf, clen);
                Log.i(T,"[client] encrypted "+msg.length+"b -> "+clen+"b ct="+hex(ct));
                Chan.send("d1", ct);
                byte[] rep = Chan.recv("d2", 10000);
                byte[] rbuf = java.util.Arrays.copyOf(rep, rep.length);
                int rlen = cc.decrypt(rbuf, 0, rep.length);
                String rtext = new String(rbuf, 0, rlen);
                Log.i(T,"[client] decrypted reply: \""+rtext+"\"");
                Log.i(T, rtext.equals("hello-from-server") ? "DATA_RESULT: PASS - AppCipher round-trip works"
                                                           : "DATA_RESULT: FAIL - reply mismatch");
                cc.destroy();
            } catch(Throwable e){ Log.e(T,"[client] data channel FAIL: "+e, e); }
            client.destroy();
        } catch(Throwable e){ Log.e(T,"[client] FAIL: "+e, e); }
    }
}
J

# --- SERVER process (the watch side): a service in :srv ---
cat > "$SRC/com/example/wsmtest/ServerService.java" <<'J'
package com.example.wsmtest;
import android.app.Service; import android.content.Intent; import android.os.IBinder; import android.util.Log;
import com.sec.android.WSM.*;
public class ServerService extends Service {
    static final String T="WSMTEST";
    static final String SERVER="34:14:5F:00:11:22", CLIENT="AA:BB:CC:DD:EE:FF";
    static String hex(byte[] b){ StringBuilder s=new StringBuilder(); for(byte x:b) s.append(String.format("%02x",x)); return s.toString(); }
    @Override public int onStartCommand(Intent i,int f,int id){ new Thread(this::runServer).start(); return START_NOT_STICKY; }
    @Override public IBinder onBind(Intent i){ return null; }
    void runServer(){
        try {
            Log.i(T,"[server] proc pid="+android.os.Process.myPid()+" daemon="+Common.is_daemon_reachable());
            Common.set_protocol_version(2);
            Server server=new Server(SERVER, CLIENT);
            Log.i(T,"[server] init OK");
            // 1<- commitment ; 2-> client challenge
            byte[] commit=Chan.recv("m1",10000);
            byte[] cbuf=new byte[136]; System.arraycopy(commit,0,cbuf,0,Math.min(commit.length,136));
            AuthPacket clientChallenge=server.generateClientChallenge(cbuf);
            Log.i(T,"[server] 2 clientChallenge("+clientChallenge.getLength()+"b)");
            Chan.send("m2", clientChallenge.getPayload());
            // 3<- server challenge ; 4-> client response
            byte[] m3=Chan.recv("m3",10000);
            AuthPacket clientResponse=server.checkAndGenerateClientResponse(new AuthPacket(m3));
            Log.i(T,"[server] 4 clientResponse("+clientResponse.getLength()+"b)");
            Chan.send("m4", clientResponse.getPayload());
            try { String cm=server.generateConfirmMessage(); Log.i(T,"[server] confirmMsg="+cm); }
            catch(Throwable e){ Log.w(T,"[server] generateConfirmMessage: "+e); }
            byte[] ks=new byte[0]; try { ks=server.getESAPKey(); } catch(Throwable e){ Log.w(T,"[server] getESAPKey (export disabled w/o daemon): "+e); }
            byte[] es=new byte[0]; try { es=server.getWSMEncKey(); } catch(Throwable e){ Log.w(T,"[server] getWSMEncKey (export disabled w/o daemon): "+e); }
            if(es.length>0) Log.i(T,"[server] WSMEncKey="+hex(es));
            if(ks.length>0) Log.i(T,"[server] ESAPKey="+hex(ks));
            // --- data channel: decrypt the client's message, verify, send a reply ---
            try {
                AppCipher sc = new AppCipher(server, 1L, new long[]{2L});
                byte[] ct = Chan.recv("d1", 10000);
                byte[] dbuf = java.util.Arrays.copyOf(ct, ct.length);
                int plen = sc.decrypt(dbuf, 0, ct.length);
                String ptext = new String(dbuf, 0, plen);
                Log.i(T,"[server] decrypted client msg: \""+ptext+"\"");
                Log.i(T, ptext.equals("hello-from-client") ? "DATA_RESULT: PASS - server decrypted client's message"
                                                           : "DATA_RESULT: FAIL - got: "+ptext);
                byte[] rep = "hello-from-server".getBytes();
                byte[] rbuf = new byte[rep.length+128]; System.arraycopy(rep,0,rbuf,0,rep.length);
                int rlen = sc.encrypt(rbuf, 0, rep.length);
                Chan.send("d2", java.util.Arrays.copyOf(rbuf, rlen));
                sc.destroy();
            } catch(Throwable e){ Log.e(T,"[server] data channel FAIL: "+e, e); }
            server.destroy();
        } catch(Throwable e){ Log.e(T,"[server] FAIL: "+e, e); }
    }
}
J

cat > "$HERE/build/AndroidManifest.xml" <<X
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$PKG">
  <application android:label="WSMTest" android:extractNativeLibs="true" android:hasCode="true">
    <activity android:name=".MainActivity" android:exported="true">
      <intent-filter><action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
    <service android:name=".ServerService" android:process=":srv" android:exported="false"/>
  </application>
  <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34"/>
</manifest>
X

# --- compile ---
echo "== javac"
find "$SRC" -name '*.java' > "$HERE/build/sources.txt"
javac -d "$HERE/build/out" -classpath "$ANDROID_JAR" -source 17 -target 17 @"$HERE/build/sources.txt"
echo "== d8"
CLASSES=$(find "$HERE/build/out" -name '*.class')
"$BT/d8" --min-api 24 --output "$HERE/build" $CLASSES --lib "$ANDROID_JAR"
echo "== aapt2 link"
"$BT/aapt2" link -I "$ANDROID_JAR" --manifest "$HERE/build/AndroidManifest.xml" \
  --min-sdk-version 24 --target-sdk-version 34 -o "$HERE/build/base.apk"
# --- assemble apk: add dex + native libs ---
cd "$HERE/build"
cp base.apk app-unsigned.apk
zip -q app-unsigned.apk classes.dex
zip -q app-unsigned.apk lib/arm64-v8a/libwsm2.so lib/arm64-v8a/libwsm2_jni.so
echo "== sign"
[ -f "$HERE/debug.keystore" ] || keytool -genkeypair -keystore "$HERE/debug.keystore" \
  -storepass android -keypass android -alias d -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=wsmtest" >/dev/null 2>&1
"$BT/zipalign" -f 4 app-unsigned.apk app.apk
"$BT/apksigner" sign --ks "$HERE/debug.keystore" --ks-pass pass:android --key-pass pass:android app.apk
echo "APK: $HERE/build/app.apk"

# --- install + run + collect ---
"$ADB" install -r "$HERE/build/app.apk"
"$ADB" logcat -c
"$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 5
LOG="$("$ADB" logcat -d -s WSMTEST:* AndroidRuntime:E)"
echo "$LOG" | sed 's/^/    /'

# --- assert: this is an integration test, fail loudly if the crypto didn't work ---
echo "----"
fails=0
# both processes must reach mutual auth
echo "$LOG" | grep -q "checkClientResponse OK" || { echo "ASSERT FAIL: no mutual-auth"; fails=1; }
# the two independent processes must derive the SAME confirm code
confirms=$(echo "$LOG" | grep -oE "confirmMsg=[A-Za-z0-9]+" | sort -u | wc -l)
nconf=$(echo "$LOG" | grep -c "confirmMsg=")
[ "$nconf" -eq 2 ] && [ "$confirms" -eq 1 ] || { echo "ASSERT FAIL: confirm codes not both present+equal (n=$nconf uniq=$confirms)"; fails=1; }
# data channel must round-trip both directions
[ "$(echo "$LOG" | grep -c "DATA_RESULT: PASS")" -ge 2 ] || { echo "ASSERT FAIL: data round-trip not PASS x2"; fails=1; }
if [ "$fails" -eq 0 ]; then
  echo "INTEGRATION TEST: PASS (mutual auth + matching confirm + bidirectional AppCipher)"; exit 0
else
  echo "INTEGRATION TEST: FAIL"; exit 1
fi
