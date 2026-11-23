import io.github.nicosp.watchbridge.transport.*;
import java.io.*;
import java.util.*;

/**
 * Dependency-free unit tests for the SAP transport layer (the parts that are pure
 * logic and need no watch / no Android / no native lib). Run via run-tests.sh.
 * Exit code 0 = all pass, 1 = failures.
 */
public class SapTests {
    static int pass = 0, fail = 0;
    static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("  PASS " + name); }
        else      { fail++; System.out.println("  FAIL " + name); }
    }
    static void eq(String name, long got, long exp) {
        ok(name + " (got=" + got + " exp=" + exp + ")", got == exp);
    }
    interface Thrower { void run() throws Exception; }
    static void throwsIO(String name, Thrower t) {
        try { t.run(); fail++; System.out.println("  FAIL " + name + " (no exception)"); }
        catch (IOException e) { pass++; System.out.println("  PASS " + name); }
        catch (Exception e)   { fail++; System.out.println("  FAIL " + name + " (" + e + ")"); }
    }
    static byte[] bytes(int... v){ byte[] b=new byte[v.length]; for(int i=0;i<v.length;i++) b[i]=(byte)v[i]; return b; }

    public static void main(String[] a) {
        System.out.println("CRC-16/ARC:");
        eq("check value \"123456789\"", Crc16.compute("123456789".getBytes()), 0xBB3D);
        eq("empty = 0",                Crc16.compute(new byte[0]), 0x0000);
        eq("single 0x00",             Crc16.compute(bytes(0x00)), 0x0000);
        eq("\"A\"",                   Crc16.compute("A".getBytes()), 0x30C0);
        eq("offset/len respected",    Crc16.compute(bytes(0xFF,'1','2','3','4','5','6','7','8','9',0xFF), 1, 9), 0xBB3D);

        System.out.println("SAP header pack/unpack:");
        // verified fields: version(5-7), frameType(4); sessionId 10 bits; frag(byte1 0-1)
        for (int ver : new int[]{0,1,7})
          for (int ft : new int[]{0,1})
            for (int frag : new int[]{0,1,2,3})
              for (int sid : new int[]{0,1,5,63,64,255,1023}) {
                  byte[] h = SapFrame.header(ver, ft, frag, sid);
                  boolean rt = SapFrame.headerVersion(h)==ver && SapFrame.headerFrameType(h)==ft
                            && SapFrame.headerFrag(h)==frag && SapFrame.headerSessionId(h)==sid;
                  if (!rt) { ok("roundtrip v="+ver+" ft="+ft+" frag="+frag+" sid="+sid, false); }
              }
        ok("header roundtrip (all combos)", true); // reached only if none failed above
        eq("header length", SapFrame.header(0,0,0,0).length, 2);
        eq("frameType bit4 set", SapFrame.header(0,1,0,0)[0] & 0xFF, 0x10);
        // frag lives in byte1, must NOT disturb byte0 / sessionId MSB
        ok("frag isolated to byte1", SapFrame.header(0,0,3,0)[0]==0 && (SapFrame.header(0,0,3,0)[1]&0x03)==3);

        System.out.println("SAP frame round-trip:");
        try {
            byte[] payload = "the quick brown fox".getBytes();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            SapFrame.writePayload(bo, payload);
            byte[] wire = bo.toByteArray();
            eq("framed size = 2+2+len+2", wire.length, 2+2+payload.length+2);
            eq("length field", ((wire[0]&0xFF)<<8)|(wire[1]&0xFF), payload.length);
            byte[] got = SapFrame.readPayload(new ByteArrayInputStream(wire));
            ok("payload recovered", Arrays.equals(got, payload));
        } catch (Exception e) { ok("frame round-trip (" + e + ")", false); }

        // empty / zero-length payload is rejected by the reader (len<=0)
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            SapFrame.writePayload(bo, new byte[0]);
            throwsIO("zero-length payload rejected on read",
                () -> SapFrame.readPayload(new ByteArrayInputStream(bo.toByteArray())));
        } catch (Exception e) { ok("zero-length setup (" + e + ")", false); }

        System.out.println("SAP frame error detection:");
        try {
            byte[] payload = "integrity".getBytes();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            SapFrame.writePayload(bo, payload);
            byte[] wire = bo.toByteArray();
            // corrupt one payload byte -> payload CRC must fail
            byte[] corrupt = wire.clone(); corrupt[5] ^= 0xFF;
            throwsIO("payload CRC mismatch detected",
                () -> SapFrame.readPayload(new ByteArrayInputStream(corrupt)));
            // corrupt a length byte -> length CRC must fail
            byte[] corruptLen = wire.clone(); corruptLen[0] ^= 0xFF;
            throwsIO("length CRC mismatch detected",
                () -> SapFrame.readPayload(new ByteArrayInputStream(corruptLen)));
            // truncated stream -> IOException (EOF)
            throwsIO("truncated frame detected",
                () -> SapFrame.readPayload(new ByteArrayInputStream(Arrays.copyOf(wire, 3))));
        } catch (Exception e) { ok("error-detection setup (" + e + ")", false); }

        System.out.println("authMode gate (shouldSkipSecurity):");
        ok("v1025 authMode0 -> skip",   SapProtocol.shouldSkipSecurity(1025, 0));
        ok("v2000 authMode0 -> skip",   SapProtocol.shouldSkipSecurity(2000, 0));
        ok("v1025 authMode3 -> secure", !SapProtocol.shouldSkipSecurity(1025, 3));
        ok("v1024 authMode0 -> secure", !SapProtocol.shouldSkipSecurity(1024, 0));
        ok("v512 authMode0 -> secure",  !SapProtocol.shouldSkipSecurity(512, 0));

        System.out.println("Protocol constants sanity:");
        eq("RFCOMM UUID", SapProtocol.SAP_RFCOMM_UUID.toString().hashCode(),
           "a49eb41e-cb06-495c-9f4f-bb80a90cdf00".hashCode());
        eq("AUTH_INIT=32",    SapProtocol.MSG_ACCESSORY_AUTH_INIT, 32);
        eq("AUTH_REQUEST=16", SapProtocol.MSG_ACCESSORY_AUTH_REQUEST, 16);
        eq("AUTH_RESPONSE=17",SapProtocol.MSG_ACCESSORY_AUTH_RESPONSE, 17);
        eq("AUTH_CONFIRM=18", SapProtocol.MSG_ACCESSORY_AUTH_CONFIRM, 18);

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
