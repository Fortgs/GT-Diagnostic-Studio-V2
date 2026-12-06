package jp.local.gtreceiver;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Static host-side pattern, no USB access. All dimensions are in the 2560x800 reference canvas. */
final class BorderPattern extends View {
    static final int W=2560,H=800;
    static final String[] MODES={"EDGE_COLORS","BLACK","GRAY","WHITE","PIXEL_LINES"};
    final Paint p=new Paint();
    int border=0, sides=0, mode=0;
    float scale=1;
    BorderPattern(Context c){super(c);setBackgroundColor(Color.BLACK);}
    void configure(int b,int s,int m){border=b;sides=s;mode=m;invalidate();}
    private void rect(Canvas c,int color,float l,float t,float r,float b){p.setColor(color);c.drawRect(l,t,r,b,p);}
    private void label(Canvas c,String s,float x,float y,int size){p.setColor(Color.WHITE);p.setTypeface(Typeface.MONOSPACE);p.setTextSize(size);p.setTextAlign(Paint.Align.CENTER);p.setAntiAlias(true);c.drawText(s,x,y,p);p.setAntiAlias(false);}
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);c.drawColor(Color.BLACK);if(getWidth()==0||getHeight()==0)return;
        scale=Math.min(getWidth()/(float)W,getHeight()/(float)H);
        c.save();c.translate((getWidth()-W*scale)/2,(getHeight()-H*scale)/2);c.scale(scale,scale);c.clipRect(0,0,W,H);
        if(mode==0){
            rect(c,0xff131b26,0,0,W,H);
            for(int x=0;x<W;x+=80)rect(c,x%320==0?0xff75818d:0xff324252,x,0,x+2,H);
            for(int y=0;y<H;y+=80)rect(c,y%320==0?0xff75818d:0xff324252,0,y,W,y+2);
            int[][] colors={{0xff19d35e,0xff007b48,0xff63e8ac,0xff25824b},{0xff287dff,0xff123cba,0xff80b6ff,0xff234d94},{0xffff3333,0xffac2121,0xffff8f8f,0xff932c2c},{0xffffe833,0xffa58b0d,0xfffff19a,0xff867119}};
            for(int k=0;k<4;k++){int d=k*48;rect(c,colors[0][k],d,192,d+48,H-192);rect(c,colors[1][k],W-d-48,192,W-d,H-192);rect(c,colors[2][k],192,d,W-192,d+48);rect(c,colors[3][k],192,H-d-48,W-192,H-d);}
            for(int x=320;x<W;x+=320)label(c,"X "+x,x,H/2-60,26);
            label(c,"2560 x 800 / Border "+border+" px",W/2,H/2+50,34);
            rect(c,Color.WHITE,W/2-20,H/2-2,W/2+20,H/2+2);rect(c,Color.WHITE,W/2-2,H/2-20,W/2+2,H/2+20);
        }else if(mode==1||mode==2||mode==3){rect(c,mode==1?Color.BLACK:mode==2?0xff808080:Color.WHITE,0,0,W,H);}
        else{
            rect(c,0xff242424,0,0,W,H);
            for(int i=0;i<4;i++){int pitch=1<<i;int x0=i*640;
                for(int x=x0;x<x0+640;x+=pitch*2)rect(c,Color.WHITE,x,0,Math.min(x+pitch,x0+640),340);
                for(int y=460;y<H;y+=pitch*2)rect(c,Color.WHITE,x0,y,x0+640,Math.min(y+pitch,H));
                label(c,pitch+" px",x0+320,418,32);
            }
        }
        if(sides==0||sides==2||sides==5)rect(c,Color.BLACK,0,0,border,H);
        if(sides==0||sides==2||sides==6)rect(c,Color.BLACK,W-border,0,W,H);
        if(sides==0||sides==1||sides==3)rect(c,Color.BLACK,0,0,W,border);
        if(sides==0||sides==1||sides==4)rect(c,Color.BLACK,0,H-border,W,H);
        c.restore();
    }
    String details(){return "reference_canvas=2560x800\nview_size="+getWidth()+"x"+getHeight()+"\nreference_to_view_scale="+Math.min(getWidth()/(float)W,getHeight()/(float)H)+"\nblack_border_reference_px="+border+"\nborder_sides="+new String[]{"ALL","TOP_BOTTOM","LEFT_RIGHT","TOP","BOTTOM","LEFT","RIGHT"}[sides]+"\npattern_mode="+MODES[mode]+"\nphysical_pixel_mapping=unverified\n";}
}
