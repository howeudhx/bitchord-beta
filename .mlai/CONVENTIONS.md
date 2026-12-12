# Conventions

## Guards (added after a mistake repeated)
- Before finishing, stop the servers and background commands you started; long-lived work goes in a job or the preview.
- Report a test, build or fix as passing only after running it in the same task; quote the command and its result, and write "Not verified:" otherwise.

## Canvas frames and stills
- Read a video frame with `PixelCopy` into a `CanvasFrameBuffers` slot, never
  `TextureView.getBitmap()` on the main thread: that calls `PixelCopy.request`
  on a waitable handler and stalls a frame. Hand a slot back with `release()`
  when done; the ring (`BufferSlots`, three slots) keeps a picture a caller is
  still drawing from being painted over.
- A frame-rate or size ceiling on an ExoPlayer source filters renditions out
  instead of scaling one down, so a source whose only rendition is above the
  ceiling needs the ceiling dropped at READY (see `newCanvasDecoder`), or the
  sleeve goes blank.
- `.mlai/DECISIONS.md` is at its 8 KB cap: put the next decision in a new file
  or trim an entry that no longer holds, not one on top of the limit.
