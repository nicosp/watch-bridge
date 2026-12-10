package com.example.wsmtest;
import android.app.Service; import android.content.Intent; import android.os.IBinder; import android.util.Log;
import com.sec.android.WSM.*;

import java.util.Arrays;
public class ServerService extends Service {
    static final String T="WSMTEST";
    static final String SERVER="34:14:5F:00:11:22", CLIENT="AA:BB:CC:DD:EE:FF";
    static String hex(byte[] b){ StringBuilder s=new StringBuilder(); for(byte x:b) s.append(String.format("%02x",x)); return s.toString(); }
    @Override public int onStartCommand(Intent i,int f,int id){ new Thread(this::runServer).start(); return START_NOT_STICKY; }
    @Override public IBinder onBind(Intent i){ return null; }
    void runServer(){
        try {
            Log.i(T,"[server] proc pid="+android.os.Process.myPid()); // no is_daemon_reachable(): hard-wired false, and re/wsm-trap-test.sh traps it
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
            try { Log.i(T,"[server] ESAPKey="+hex(server.getESAPKey().toByteArray())); }
            catch(Throwable e){ Log.w(T,"[server] getESAPKey: "+e); }
            // --- data channel: decrypt the client's message, verify, send a reply ---
            try {
                AppCipher sc = new AppCipher(server, 1L, new long[]{2L});
                byte[] ct = Chan.recv("d1", 10000);
                byte[] dbuf = Arrays.copyOf(ct, ct.length);
                int plen = sc.decrypt(dbuf, 0, ct.length);
                String ptext = new String(dbuf, 0, plen);
                Log.i(T,"[server] decrypted client msg: \""+ptext+"\"");
                Log.i(T, ptext.equals("hello-from-client") ? "DATA_RESULT: PASS - server decrypted client's message"
                                                           : "DATA_RESULT: FAIL - got: "+ptext);
                byte[] rep = "hello-from-server".getBytes();
                byte[] rbuf = new byte[rep.length+128]; System.arraycopy(rep,0,rbuf,0,rep.length);
                int rlen = sc.encrypt(rbuf, 0, rep.length);
                Chan.send("d2", Arrays.copyOf(rbuf, rlen));
                sc.destroy();
            } catch(Throwable e){ Log.e(T,"[server] data channel FAIL: "+e, e); }
            server.destroy();
        } catch(Throwable e){ Log.e(T,"[server] FAIL: "+e, e); }
    }
}
