PROTOCOL (big-endian)
Video stream header, 32 bytes: 0 "DEXV"; 4 u16 version=1; 6 u16 0; 8 "h264";
12 u32 width; 16 u32 height; 20 u32 dpi; 24 u32 displayId; 28 u16 fps; 30 u16 0.
Frame header, 16 bytes: 0 u32 length; 4 u32 flags (1=config, 2=keyframe); 8 u64 ptsUs.
Payload is one Annex B access unit.
Control header, 8 bytes: 0 u8 type; 1 u8 flags; 2 u16 seq; 4 u32 length (max 262144).
01 MOUSE 12B: 0 u8 action(0 move,1 down,2 up); 1 u8 button(0 none,1 left,2 right,
   3 middle); 2 u16 buttons(Android BUTTON_* mask); 4 i32 x; 8 i32 y
02 SCROLL 16B: 0 i32 x; 4 i32 y; 8 f32 h; 12 f32 v
03 KEY 12B: 0 u8 action(0 down,1 up); 1 u8 repeat; 2 u16 0; 4 u32 keycode; 8 u32 meta
04 TEXT utf-8
05 CLIPBOARD utf-8 (reserved, M4)
06 LAUNCH_APP utf-8 package
07 REQUEST_KEYFRAME empty
08 SCREEN_POWER u8 (reserved, M4)
Reserved types are read and ignored. A wrong length closes the connection.
Reserved for M3 (document only): launcher talks to the server on 127.0.0.1:27185 with
the same control framing plus a per-session token.
