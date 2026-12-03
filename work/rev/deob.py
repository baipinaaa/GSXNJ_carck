from unicorn import *
from unicorn.arm64_const import *
from elftools.elf.elffile import ELFFile

PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
segs=[]
for s in e.iter_segments():
    if s['p_type']=='PT_LOAD':
        segs.append((s['p_vaddr'], s['p_offset'], s['p_filesz'], s['p_memsz']))

BASE=0x0
mu=Uc(UC_ARCH_ARM64, UC_MODE_ARM)
PAGE=0x1000
# map whole ranges
for va,off,fsz,msz in segs:
    start=va & ~(PAGE-1)
    end=(va+msz+PAGE-1)&~(PAGE-1)
    try:
        mu.mem_map(start, end-start)
    except UcError as ex:
        pass
    mu.mem_write(va, data[off:off+fsz])
STACK=0x20000000
mu.mem_map(STACK, 0x20000)
# start at 0x1ba20c, emulate until 0x1ba6b0
start=0x1ba20c; stop=0x1ba6b0
mu.reg_write(UC_ARM64_REG_SP, STACK+0x10000)
mu.reg_write(UC_ARM64_REG_X29, STACK+0x10000)
mu.reg_write(UC_ARM64_REG_X24, 0x30000000)  # tpidr
mu.mem_map(0x30000000, 0x1000)
mu.mem_write(0x30000000+0x28, b'\x00'*8)
try:
    mu.emu_start(start, stop, count=200000)
except UcError as ex:
    print('emu err', ex, hex(mu.reg_read(UC_ARM64_REG_PC)))
sp=mu.reg_read(UC_ARM64_REG_X29)
buf=mu.mem_read(sp,0x60)
print('stack@-0x30:', bytes(mu.mem_read(sp-0x30,0x40)))
print('sp buf:', bytes(mu.mem_read(sp,0x60)))
