package jp.local.gtreceiver;
final class Packet {
    static byte[] request() { byte[] a=new byte[64]; a[0]=0x66; return a; }
    static long u32(byte[] a,int i) { return (a[i]&255L)|((a[i+1]&255L)<<8)|((a[i+2]&255L)<<16)|((a[i+3]&255L)<<24); }
    static boolean valid(byte[] a,int n) {return n==64 && (a[0]&255)==0x99 && (a[1]&255)==0xc8 && a[2]==0x40 && a[3]==0 && a[8]==0 && a[60]==0x44 && a[61]==0x47 && a[62]==0;}
    static String hex(byte[] a,int n) { StringBuilder s=new StringBuilder(); for(int i=0;i<Math.min(n,a.length);i++){if(i>0)s.append(' ');int x=a[i]&255;s.append("0123456789abcdef".charAt(x>>>4)).append("0123456789abcdef".charAt(x&15));}return s.toString(); }
}
