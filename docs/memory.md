# Memory and resource lifetime

Java manages CPU storage. Swift ARC manages native objects retained behind
Panama handles. Metal submission completion determines when a GPU resource
can be recycled or released.

- Use confined arenas for synchronous ABI calls that need temporary storage.
  Close long-lived shared arenas at the end of their owning lifetime. Reuse
  established rings and pools for work performed on every draw or frame.
- Pair native handle retention with one release path. Check device, format,
  size and range at the bridge boundary before encoding work. Keep Java handle
  addresses valid throughout the native call.
- Use `MetalDestructionQueue` to defer releases until the last GPU submission
  that can access the object has completed. For rebuilt resources, publish the
  replacement before retiring the old generation.
- Keep GPU copies, history and inter-pass ordering on the GPU. Reserve explicit
  CPU readback for operations such as diagnostics outside the normal frame
  path.

See [Native Metal renderer](metal-renderer.md) for submission ownership.
