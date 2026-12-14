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
#ifdef __cplusplus
}
#endif
