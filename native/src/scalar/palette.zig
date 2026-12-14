pub fn pack(src: *const [4096]u32, dst: *[256]u64) i32 {
    for (dst, 0..) |*word, i| {
        var value: u64 = 0;
        for (0..16) |j| {
            const v = src[i * 16 + j];
            if (v > 15) return -3;
            value |= @as(u64, v) << @intCast(4 * j);
        }
        word.* = value;
    }
    return 0;
}
