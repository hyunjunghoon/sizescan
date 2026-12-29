import subprocess, os, base64, sys
F='/home/claude/lab/frames/'
S=[ # file, line1, line2 (accent), sub, dark, vertical offset of the phone, zoom crop (y start fraction)
 ('1','n1_result','3.4 MB','→ 195 KB','PDF under 200 KB. Text stays selectable.',False,824),
 ('2','n2_sizes','Pick the','exact KB','10 KB to 5 MB, or type your own limit',False,690),
 ('3','n3_home','Compress PDF,','photo or paper','One app for files, photos and scans',False,690),
 ('4','n4_signature','Signature','under 20 KB','JPG for online application forms',False,824),
 ('5','n5_range','Minimum size?','Set it too.','For portals that also reject small files',False,690),
 ('6','n7_home_dark','No watermark.','No login.','Works offline. Files stay on your phone.',True,690),
]
CSS='''*{margin:0;box-sizing:border-box}body{width:1080px;height:1920px;overflow:hidden;font-family:"Inter Display","Inter",sans-serif;-webkit-font-smoothing:antialiased}
.p{width:1080px;height:1920px;position:relative;text-align:center;background:linear-gradient(180deg,#dfeafd 0%,#eef4ff 42%,#ffffff 100%);color:#0b1b3f}
.d{background:linear-gradient(180deg,#0b1633 0%,#132352 100%);color:#fff}
h1{padding-top:112px;font-weight:800;font-size:132px;line-height:1.02;letter-spacing:-5px}h1 b{display:block;color:#1a73e8;font-weight:800}.d h1 b{color:#8ab4f8}
p{margin-top:30px;font-size:43px;font-weight:500;letter-spacing:-.4px;color:#41507a}.d p{color:#c5d2f3}
.f{position:absolute;left:50%;top:560px;border-radius:78px;background:#0b1b3f;padding:20px;box-shadow:0 40px 90px rgba(16,42,100,.28)}.d .f{background:#000;box-shadow:0 0 0 3px #33436f,0 40px 90px rgba(0,0,0,.5)}
.f img{display:block;width:100%;border-radius:60px}'''
os.makedirs('out',exist_ok=True)
for n,f,a,b,s,d,w in S:
    img=base64.b64encode(open(F+f+'.png','rb').read()).decode()
    open('p.html','w').write(f'<!doctype html><meta charset=utf-8><style>{CSS}</style><div class="p{" d" if d else ""}"><h1>{a}<b>{b}</b></h1><p>{s}</p><div class=f style="width:{w}px;margin-left:-{w//2}px"><img src="data:image/png;base64,{img}"></div></div>')
    subprocess.run(['google-chrome','--headless=new','--no-sandbox','--disable-gpu','--hide-scrollbars','--force-device-scale-factor=1','--window-size=1080,1920',f'--screenshot=out/sizescan_120_{n}.png','p.html'],capture_output=True,timeout=90)
from PIL import Image
W=Image.new('RGB',(6*330,580),'#888')
for i in range(6):
    a=Image.open(f'out/sizescan_120_{i+1}.png').convert('RGB'); print(a.size,end=' '); a=a.resize((320,569),Image.LANCZOS); W.paste(a,(i*330+5,5))
W.save('sheet.png')
