#!/usr/bin/env python3
"""Download missing apt dependencies into a project-local prefix, without root."""
import apt
import os
from pathlib import Path
import subprocess
import sys
r=Path(__file__).resolve().parents[1]
cache=apt.Cache();todo=list(sys.argv[1:]);seen=set();packages=[]
while todo:
 name=todo.pop()
 if name in seen:continue
 seen.add(name)
 if name not in cache or cache[name].candidate is None:raise SystemExit('No apt candidate: '+name)
 pkg=cache[name]
 if pkg.is_installed:continue
 packages.append(name)
 for group in pkg.candidate.dependencies:
  choices=[d.name for d in group.or_dependencies if d.name in cache]
  if any(cache[c].is_installed for c in choices):continue
  if choices:todo.append(choices[0])
downloads=r/'.tools/debs';prefix=r/'.tools/build-deps'
downloads.mkdir(parents=True,exist_ok=True);prefix.mkdir(parents=True,exist_ok=True)
if packages:
 print('Project-local dependencies:', ' '.join(packages),flush=True)
 subprocess.run(['apt-get','download',*packages],cwd=str(downloads),check=True)
 for path in downloads.glob('*.deb'):
  subprocess.run(['dpkg-deb','-x',str(path),str(prefix)],check=True)
 with (r/'logs/local-build-dependencies.txt').open('a') as out:
  for name in packages:out.write(name+'='+cache[name].candidate.version+'\n')
# Debian ROS configs embed their installation prefix; relocate project-local copies.
 for p in list((prefix/'opt/ros/noetic').rglob('*.cmake'))+list((prefix/'opt/ros/noetic').rglob('*.pc')):
  p.write_text(p.read_text().replace('/opt/ros/noetic',str(prefix/'opt/ros/noetic')))
 for p in (prefix/'usr/lib').rglob('CGALConfig-installation-dirs.cmake'):
  p.write_text('set(CGAL_ROOT \"'+str(prefix/'usr')+'\")\n')
subprocess.run(['/usr/bin/python3',str(r/'scripts/repair_local_deps.py')],check=True)
print(prefix)
