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
