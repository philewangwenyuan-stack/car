import importlib.util
from pathlib import Path
import socket
import struct
import threading
import time
import unittest

path=Path(__file__).resolve().parents[1]/'ros/simulation/src/transcar_sim/scripts/plc_server.py'
spec=importlib.util.spec_from_file_location('plc', path)
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)

def request(fc, addr, value): return struct.pack('>BHH',fc,addr,value)
class Tests(unittest.TestCase):
    def setUp(self): self.p=m.PLC(timeout=.03)
    def write(self,a,v): return self.p.request(request(6,a,v & 65535))
    def drive(self):
        self.p.set_feedback(.2,.3,.1)
        self.write(802,1);self.write(804,-50);self.write(806,-20)
    def test_signed_motion(self):
        self.drive();self.assertEqual(self.p.command(),(.5,.2))
    def test_reverse(self):
        self.drive();self.write(804,50);self.write(806,20)
        self.assertEqual(self.p.command(),(-.5,-.2))
    def test_parking(self):
        self.drive();self.write(802,2);self.assertEqual(self.p.command(),(0.,0.))
    def test_command_watchdog(self):
        self.drive();self.p.last_motion-=1;self.assertEqual(self.p.command(),(0.,0.))
    def test_feedback_watchdog(self):
        self.drive();self.p.last_feedback-=1;self.assertEqual(self.p.command(),(0.,0.))
    def test_latched_estop(self):
        self.drive();self.write(818,1);self.write(804,-50)
        self.assertEqual(self.p.command(),(0.,0.));self.write(818,0)
        self.assertEqual(self.p.command(),(0.,0.));self.write(809,1)
        self.assertEqual(self.p.command(),(0.,0.))
    def test_measured_feedback_not_echo(self):
        self.drive();reply=self.p.request(request(3,830,29));values=struct.unpack('>29H',reply[2:])
        self.assertEqual((values[4],values[6],values[8]),(20,30,6))
        self.assertNotEqual(values[4],self.p.registers[804])
    def test_exception(self):
        self.assertEqual(self.p.request(request(16,804,2)),bytes([0x90,1]))
        self.assertEqual(self.p.request(request(6,805,1)),bytes([0x86,2]))
        self.assertEqual(self.p.request(request(3,830,0)),bytes([0x83,3]))
    def test_tcp_fragmentation_and_transaction(self):
        with m.Server(('127.0.0.1',0),m.Handler) as srv:
            srv.plc=self.p
            thread=threading.Thread(target=srv.serve_forever);thread.start()
            try:
                with socket.create_connection(srv.server_address,timeout=1) as client:
                    frame=struct.pack('>HHHB',42,0,6,1)+request(6,804,65526)
                    client.sendall(frame[:3]);client.sendall(frame[3:])
                    self.assertEqual(m.receive(client,len(frame)),frame)
                    client.sendall(struct.pack('>HHHB',43,0,6,1)+request(3,830,29))
                    header=m.receive(client,7)
                    tid,proto,length,unit=struct.unpack('>HHHB',header)
                    self.assertEqual((tid,proto,length,unit),(43,0,61,1))
                    self.assertEqual(len(m.receive(client,length-1)),60)
            finally: srv.shutdown();thread.join()

if __name__=='__main__': unittest.main(verbosity=2)
