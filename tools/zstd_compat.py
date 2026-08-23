"""zstd decompress that works on Python 3.14+ (stdlib compression.zstd) and
older interpreters (pip package `zstandard`). AI-MOTHERSHIP runs 3.12."""
try:
    from compression import zstd as _z

    def decompress(data):
        return _z.decompress(data)
except ImportError:  # pragma: no cover - depends on interpreter
    import zstandard as _z

    def decompress(data):
        # max_output_size required because DH's Z_STD_BLOCK frames don't
        # always carry the content size header
        return _z.ZstdDecompressor().decompress(data, max_output_size=1 << 26)
