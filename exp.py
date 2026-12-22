import ctypes,os,subprocess,sys,winreg,tempfile
sys.path.insert(0,'tests')
from support import m
k=ctypes.windll.kernel32; MB=1<<20
B=r"Software\Microsoft\Windows\CurrentVersion\Explorer\BitBucket\Volume"
def guid(root):
    v=ctypes.create_unicode_buffer(64); k.GetVolumeNameForVolumeMountPointW(root,v,64); return v.value[v.value.index('{'):v.value.index('}')+1]
def dp(t):
    p=tempfile.mktemp('.txt'); open(p,'w').write(t); r=subprocess.run(['diskpart','/s',p],capture_output=True,text=True,errors='replace'); print('RES diskpart',r.returncode)
def put(root,name,mb):
    p=root+name
    with open(p,'wb') as f: f.write(b'\1'*MB*mb)
    st=m.recycle_bin_state(p)
    try: m.delete_file(p,True,interactive=False); res='recycled'
    except OSError as e: res='REFUSED '+str(e)[:22]
    print('RES',root,name,mb,st,res,'exists',os.path.exists(p),'used',m._recycle_bin_used(root)//MB)
for fs,L in (('ntfs','S'),('exfat','U')):
    vhd=os.path.join(tempfile.gettempdir(),fs+'.vhd'); root=L+':\\'
    dp(f'create vdisk file="{vhd}" maximum=600 type=expandable\nselect vdisk file="{vhd}"\nattach vdisk\ncreate partition primary\nformat fs={fs} quick\nassign letter={L}\n')
    try: winreg.OpenKey(winreg.HKEY_CURRENT_USER,B+"\\"+guid(root)); had=True
    except OSError: had=False
    v=ctypes.create_unicode_buffer(32); k.GetVolumeInformationW(root,None,0,None,None,None,v,32)
    print('RES ==',v.value,'type',k.GetDriveTypeW(root),'key existed',had)
    for n,mb in (('a',20),('b',20),('c',25),('d',70)): put(root,n+'.m2ts',mb)
