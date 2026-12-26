# Test clip: public-domain NASA portrait (Eileen Collins), panned quickly. Uneven frame times, stored sideways like phone video.
import cv2, numpy as np, subprocess, skimage.data
im=cv2.resize(skimage.data.astronaut()[:,:,::-1],(640,640),interpolation=cv2.INTER_CUBIC)
W=360; p=subprocess.Popen('ffmpeg -y -loglevel error -f rawvideo -pix_fmt bgr24 -s 360x640 -r 30 -i - -vf "select=not(eq(mod(n\\,7)\\,3)),transpose=1" -fps_mode vfr -c:v libx264 -crf 16 -pix_fmt yuv420p -colorspace bt709 /tmp/a.mp4',shell=True,stdin=subprocess.PIPE)
for n in range(210):
    x=int(round(140+140*np.sin(2*np.pi*n/90))); f=im[:,x:x+W].copy()
    for b in range(9): f[0:28,b*40:b*40+40]=(110,110,235) if n>>b&1 else (110,110,20)
    p.stdin.write(f.tobytes())
p.stdin.close(); p.wait()
subprocess.check_call('ffmpeg -y -loglevel error -display_rotation 90 -i /tmp/a.mp4 -c copy app/src/androidTestFull/assets/pan.mp4',shell=True)
