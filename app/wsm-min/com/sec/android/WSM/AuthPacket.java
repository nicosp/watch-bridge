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
