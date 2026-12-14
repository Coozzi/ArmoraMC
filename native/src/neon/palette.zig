// Fixed 128-bit lanes. Narrow four groups of indices, then merge
// neighbouring nibbles in each little-endian halfword.
pub fn pack(src: *const [4096]u32, dst: *[256]u64) i32 {
    const V = @Vector(4, u32);
    const H = @Vector(8, u16);
    const B = @Vector(8, u8);
    var seen: V = @splat(0);
    for (dst, 0..) |*word, i| {
        const a: V = src[i * 16 ..][0..4].*;
        const b: V = src[i * 16 + 4 ..][0..4].*;
        const c: V = src[i * 16 + 8 ..][0..4].*;
        const d: V = src[i * 16 + 12 ..][0..4].*;
        seen |= a | b | c | d;
        const order = @Vector(8, i32){ 0, 1, 2, 3, ~@as(i32, 0), ~@as(i32, 1), ~@as(i32, 2), ~@as(i32, 3) };
        const lo: B = @truncate(@shuffle(u32, a, b, order));
        const hi: B = @truncate(@shuffle(u32, c, d, order));
        const pairs: H = @bitCast(@Vector(2, u64){ @bitCast(lo), @bitCast(hi) });
        const bytes: B = @truncate(pairs | (pairs >> @splat(4)));
        word.* = @bitCast(bytes);
    }
    return if (@reduce(.Or, seen) > 15) -3 else 0;
}
