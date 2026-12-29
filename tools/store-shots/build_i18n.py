import base64, os, glob, sys, html
from playwright.sync_api import sync_playwright
from texts import T
FR='/home/claude/lab/frames29/'; X='/home/claude/lab/store/fonts/x/'
FRAMES=[('n1_result',False,824),('n2_sizes',False,690),('n3_home',False,690),('n4_signature',False,824),('n5_range',False,690),('n7_home_dark',True,690)]
def ff(script):
    out=''
    for w in (500,800):
        f=glob.glob(f'{X}fontsource-noto-sans-{script}-*/files/noto-sans-{script}-{script}-{w}-normal.woff2')[0]; out+=f'@font-face{{font-family:"N{script}";font-weight:{w};src:url(data:font/woff2;base64,{base64.b64encode(open(f,"rb").read()).decode()}) format("woff2")}}'
    return out
FONT={'latin':('"Inter Display","Inter",sans-serif','',1.02,-5),'ko':('"Inter Display","Noto Sans CJK KR",sans-serif','',1.14,-5),'ja':('"Inter Display","Noto Sans CJK JP",sans-serif','',1.14,-4),'tw':('"Inter Display","Noto Sans CJK TC",sans-serif','',1.14,-2),'deva':('"Inter Display","Ndevanagari",sans-serif',ff('devanagari'),1.24,-1)}
for s,n in (('thai','thai'),('arabic','arabic'),('bengali','bengali'),('tamil','tamil'),('telugu','telugu'),('kannada','kannada'),('malayalam','malayalam'),('gujarati','gujarati')): FONT[s]=(f'"Inter Display","N{n}",sans-serif',ff(n),1.26,-1)
CSS='''*{margin:0;box-sizing:border-box}body{width:1080px;height:1920px;overflow:hidden;-webkit-font-smoothing:antialiased}
.p{width:1080px;height:1920px;position:relative;text-align:center;background:linear-gradient(180deg,#dfeafd 0%,#eef4ff 42%,#ffffff 100%);color:#0b1b3f}
.d{background:linear-gradient(180deg,#0b1633 0%,#132352 100%);color:#fff}
.t{position:absolute;left:0;right:0;top:0;height:560px;display:flex;flex-direction:column;align-items:center;justify-content:center;padding-top:22px}
h1{font-weight:800;font-size:132px;white-space:nowrap}h1 span,h1 b{display:block;width:max-content;margin:0 auto}h1 b{color:#1a73e8;font-weight:800}.d h1 b{color:#8ab4f8}
.s{margin-top:28px;font-size:43px;line-height:1.28;font-weight:500;letter-spacing:-.4px;color:#41507a;white-space:nowrap;width:max-content}.d .s{color:#c5d2f3}
.f{position:absolute;left:50%;top:560px;border-radius:78px;background:#0b1b3f;padding:20px;box-shadow:0 40px 90px rgba(16,42,100,.28)}.d .f{background:#000;box-shadow:0 0 0 3px #33436f,0 40px 90px rgba(0,0,0,.5)}
.f img{display:block;width:100%;border-radius:60px}'''
FIT='''()=>{const h=document.querySelector('h1'),s=document.querySelector('.s');let z=132;const w=()=>Math.max(...[...h.children].map(e=>e.getBoundingClientRect().width));while(w()>980&&z>70){z-=2;h.style.fontSize=z+'px'}let y=43;while(s.getBoundingClientRect().width>984&&y>34){y-=.5;s.style.fontSize=y+'px'}return [z,y,Math.round(w()),Math.round(s.getBoundingClientRect().width),Math.round(document.querySelector('.t').scrollHeight)]}'''
langs=sys.argv[1:] or list(T)
with sync_playwright() as p:
    b=p.chromium.launch(); pg=b.new_page(viewport={'width':1080,'height':1920})
    for l in langs:
        pre,fk,rows=T[l]; fam,face,lh,ls=FONT[fk]; os.makedirs(f'i18n/{l}',exist_ok=True); info=[]
        for i,((a,c,s),(f,d,w)) in enumerate(zip(rows,FRAMES)):
            im=base64.b64encode(open(f'{FR}{pre}_{f}.png','rb').read()).decode(); rtl=' dir=rtl' if pre in('ar','fa','ur') else ''
            pg.set_content(f'<!doctype html><meta charset=utf-8><style>{face}{CSS}body{{font-family:{fam}}}h1{{line-height:{lh};letter-spacing:{ls}px}}</style><div class="p{" d" if d else ""}"><div class=t{rtl}><h1><span>{html.escape(a)}</span><b>{html.escape(c)}</b></h1><div class=s>{html.escape(s)}</div></div><div class=f style="width:{w}px;margin-left:-{w//2}px"><img src="data:image/png;base64,{im}"></div></div>',wait_until='load')
            pg.evaluate('document.fonts.ready'); info.append(pg.evaluate(FIT)); pg.screenshot(path=f'i18n/{l}/sizescan_120_{l}_{i+1}.png')
        print(l,info,flush=True)
    b.close()
