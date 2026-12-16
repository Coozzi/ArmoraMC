const Bytes = @Vector(16, u8);
const Half = @Vector(8, u8);

fn lookup(ids: Bytes, table: Bytes) Bytes {
    return asm ("tbl %[result].16b, { %[table].16b }, %[ids].16b"
        : [result] "=w" (-> Bytes),
        : [table] "w" (table),
          [ids] "w" (ids),
    );
}

// Map palette indices in order of first appearance. Only the 16 possible
// original IDs cross back to Java for palette object resolution.
pub fn read(comptime neon: bool, src: *const [256]u64, dst: *[4096]u32, order: *[16]u8) u8 {
    var mapping = [_]u8{255} ** 16;
    var count: u8 = 0;
    for (src, 0..) |word, i| {
        const out = dst[i * 16 ..][0..16];
        const first = word & 15;
        if (word == first * 0x1111111111111111 and mapping[first] != 255) {
            @memset(out, mapping[first]);
            continue;
        }
        if (neon) {
            const bytes: Half = @bitCast(word);
            const lo = bytes & @as(Half, @splat(15));
            const hi = bytes >> @splat(4);
            const ids = @shuffle(u8, lo, hi, @Vector(16, i32){ 0, -1, 1, -2, 2, -3, 3, -4, 4, -5, 5, -6, 6, -7, 7, -8 });
            const mapped = lookup(ids, mapping);
            if (count == 16 or @reduce(.Max, mapped) != 255) {
                out.* = @as(@Vector(16, u32), mapped);
                continue;
            }
        }
        // At most 16 words introduce an ID. Visit these in nibble order.
        for (out, 0..) |*v, j| {
            const id: u8 = @intCast((word >> @intCast(j * 4)) & 15);
            if (mapping[id] == 255) {
                order[count] = id;
                mapping[id] = count;
                count += 1;
            }
            v.* = mapping[id];
        }
    }
    return count;
}
