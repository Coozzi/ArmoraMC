#pragma once
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
uint32_t mc_native_abi_version(void);
int32_t mc_pack_palette4(const uint32_t*, size_t, uint64_t*, size_t);
int32_t mc_pack_palette4_scalar(const uint32_t*, size_t, uint64_t*, size_t);
int32_t mc_pack_palette4_neon(const uint32_t*, size_t, uint64_t*, size_t);
/* Packs 1..16 contiguous 4096-value sections into 256 words each.
 * input_count must be a multiple of 4096; output_count must equal
 * (input_count / 4096) * 256. Returns the same statuses as mc_pack_palette4
 * (-1 invalid input/count, -2 invalid output/count, -3 invalid palette value).
 * Discard all output words if the return value is nonzero.
 */
int32_t mc_pack_palette4_batch(const uint32_t*, size_t, uint64_t*, size_t);
#ifdef __cplusplus
}
#endif
