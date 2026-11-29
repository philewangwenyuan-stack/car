#!/usr/bin/env python3
from pathlib import Path
r=Path(__file__).resolve().parents[1];prefix=r/'.tools/build-deps'
for p in prefix.rglob('*'):
 if not p.is_symlink() or p.exists(): continue
 target=p.resolve()
 try:relative=target.relative_to(prefix)
 except ValueError:continue
 system=Path('/')/relative
 if system.exists():
  p.unlink();p.symlink_to(system)
  print(p.relative_to(prefix),'->',system)
