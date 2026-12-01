import sys, types, json, asyncio
import os; sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
for name in ("aiortc","aiortc.mediastreams","websockets","websockets.exceptions"):
    m = types.ModuleType(name); sys.modules[name]=m
a=sys.modules["aiortc"]
for n in ("RTCConfiguration","RTCIceServer","RTCPeerConnection","RTCSessionDescription"): setattr(a,n,object)
sys.modules["aiortc.mediastreams"].MediaStreamError=Exception
w=sys.modules["websockets"]; w.connect=None
for n in ("ConnectionClosed","InvalidStatus","InvalidURI"): setattr(sys.modules["websockets.exceptions"],n,Exception)
try:
    import signaling
except Exception as e:
    # signaling may import names differently; stub the module wholesale
    sys.modules["signaling"]=types.SimpleNamespace(SignalingClient=object)
import session

class Chan:
    label="control"; readyState="open"
    def __init__(s): s.h={}; s.sent=[]
    def on(s,ev):
        def deco(f): s.h[ev]=f; return f
        return deco
    def send(s,m): s.sent.append(m)

events=[]
c=session.Controller(lambda n,p: events.append((n,p)))
ch=Chan(); c._attach_control(object(), ch)
assert ("control",True) in events
ch.h["message"](json.dumps({"type":"status","activeCamera":"front","batteryLevel":55}))
assert c.remote["activeCamera"]=="front" and ("remote",c.remote) in events
ch.h["message"]("garbage"); ch.h["message"](b"bytes"); ch.h["message"](json.dumps({"type":"x"}))
assert c.remote["batteryLevel"]==55  # bad packets ignored
assert c.send_command("toggle_flash") and ch.sent==['{"cmd":"toggle_flash"}']
assert c.send_command("set_resolution","1080p") and ch.sent[-1]=='{"cmd":"set_resolution","value":"1080p"}'
assert not c.send_command("set_resolution","8k") and not c.send_command("rm -rf")
ch.readyState="closed"; assert not c.send_command("reconnect"); ch.readyState="open"
# stale channel must not mutate state after replacement
ch2=Chan(); c._attach_control(object(), ch2)
ch.h["message"](json.dumps({"type":"status","activeCamera":"rear"})); assert c.remote["activeCamera"]=="front"
ch.h["close"](); assert c.control is ch2
ch2.h["close"](); assert c.control is None and c.remote is None and events[-2:]==[("control",False),("remote",None)]

# kill() sends disconnect first when channel is open
class FakeVcam:
    active=False
    def push_black(s): pass
    def close(s): pass
c.vcam=FakeVcam()
ch3=Chan(); c._attach_control(object(), ch3)
asyncio.run(c.kill())
assert ch3.sent==['{"cmd":"disconnect"}'], ch3.sent
assert ("phase","idle") in events
# route classification helper never raises on junk
assert session.route_kind(object())=="?" and session.path_info(object())=="path unknown"
print("SESSION TESTS PASSED")
