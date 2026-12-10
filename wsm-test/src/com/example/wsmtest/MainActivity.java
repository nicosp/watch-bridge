package com.example.wsmtest;
import android.app.Activity; import android.content.Intent; import android.os.Bundle; import android.util.Log;
import com.sec.android.WSM.*;

import java.util.Arrays;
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
            Log.i(T,"[client] proc pid="+android.os.Process.myPid()); // no is_daemon_reachable(): hard-wired false, and re/wsm-trap-test.sh traps it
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
            try { Log.i(T,"[client] ESAPKey="+hex(client.getESAPKey().toByteArray())); }
            catch(Throwable e){ Log.w(T,"[client] getESAPKey: "+e); }
            // --- data channel: encrypt a message with the session key, send to server ---
            try {
                AppCipher cc = new AppCipher(client, 1L, new long[]{2L});
                byte[] msg = "hello-from-client".getBytes();
                byte[] buf = new byte[msg.length+128]; System.arraycopy(msg,0,buf,0,msg.length);
                int clen = cc.encrypt(buf, 0, msg.length);
                byte[] ct = Arrays.copyOf(buf, clen);
                Log.i(T,"[client] encrypted "+msg.length+"b -> "+clen+"b ct="+hex(ct));
                Chan.send("d1", ct);
                byte[] rep = Chan.recv("d2", 10000);
                byte[] rbuf = Arrays.copyOf(rep, rep.length);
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
