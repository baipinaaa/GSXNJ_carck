# 解 .so 内 XOR 混淆字符串：把镜像整体搬到高地址跑（0 页在 unicorn 上不可映射）
import sys, re, bisect
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
from unicorn import *
from unicorn.arm64_const import *

PATH='work/lib64/libVPhoneGaGaLib.so'
BASE=0x100000000
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
PAGE=0x1000
mu=Uc(UC_ARCH_ARM64, UC_MODE_ARM)
def mapr(a,b):
    a&=~(PAGE-1); b=(b+PAGE-1)&~(PAGE-1)
    try: mu.mem_map(a,b-a); return True
    except UcError: return False
segs=[s for s in e.iter_segments() if s['p_type']=='PT_LOAD']
lo=min(s['p_vaddr'] for s in segs); hi=max(s['p_vaddr']+s['p_memsz'] for s in segs)
assert mapr(BASE+lo, BASE+hi), 'map fail'
for s in segs:
    mu.mem_write(BASE+s['p_vaddr'], data[s['p_offset']:s['p_offset']+s['p_filesz']])
STACK=BASE+0x20000000; HEAP=BASE+0x30000000
mapr(STACK, STACK+0x100000); mapr(HEAP, HEAP+0x100000)

text=[s for s in e.iter_sections() if s.name=='.text'][0]
code=data[text['sh_offset']:text['sh_offset']+text['sh_size']]
md=Cs(CS_ARCH_ARM64,CS_MODE_ARM)
ins=list(md.disasm(code,text['sh_addr']))
marks=[i.address for i in ins if i.mnemonic=='eor' and '0x66666666' in i.op_str]
starts=[i.address for i in ins if i.mnemonic=='stp' and i.op_str.startswith('x29, x30, [sp, #-')]
print('marks',len(marks),'fnstarts',len(starts)); sys.stdout.flush()

def hook(uc, addr, size, ud):
    pass
mu.hook_add(UC_HOOK_CODE, hook)

res={}
for a in marks:
    k=bisect.bisect_left(starts,a)-1
    if k<0: continue
    start=starts[k]
    if start in res: continue
    for r in range(31): mu.reg_write(UC_ARM64_REG_X0+r, 0)
    mu.reg_write(UC_ARM64_REG_SP, STACK+0x80000)
    mu.reg_write(UC_ARM64_REG_X29, STACK+0x80000)
    mu.reg_write(UC_ARM64_REG_LR, 0)
    try:
        mu.emu_start(BASE+start, 0, count=6000)
    except UcError:
        pass
    got=set()
    for base,size in ((STACK,0x20000),(HEAP,0x20000)):
        try: buf=bytes(mu.mem_read(base,size))
        except UcError: continue
        for m in re.finditer(rb'[ -~]{5,100}', buf):
            got.add(m.group())
    res[start]=got
allstr=set()
for v in res.values(): allstr|=v
print('unique strings', len(allstr))
with open('work/rev/native_strs.txt','w',encoding='utf-8') as f:
    for s in sorted(allstr):
        f.write(s.decode()+'\n')
