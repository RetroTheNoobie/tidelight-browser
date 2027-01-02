#include <stddef.h>
#include <stdint.h>
// The Rust part, see core/src/lib.rs and core/src/wire.rs.
uint8_t *tidelight_call(int32_t op, const uint8_t *args, size_t length, size_t *size);
void tidelight_free(uint8_t *answer, size_t size);
