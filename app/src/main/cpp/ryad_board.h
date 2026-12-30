#ifndef RYAD_BOARD_H
#define RYAD_BOARD_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define RYAD_BOARD_SIDE 8u
#define RYAD_BOARD_CELLS 64u
#define RYAD_NO_MOVE UINT32_C(0xffffffff)

/*
 * Board cells contain a tile type in [0, 255].  The value 0xff represents
 * an empty cell.  The functions do not allocate and do not retain pointers.
 * They are suitable for JNI, a desktop simulator, or another game later.
 */
int ryad_has_match_u8(const uint8_t board[RYAD_BOARD_CELLS]);

/* powers may be NULL.  A non-zero power makes the swap a legal move. */
int ryad_swap_makes_match_u8(
    uint8_t board[RYAD_BOARD_CELLS],
    const uint8_t powers[RYAD_BOARD_CELLS],
    uint32_t first,
    uint32_t second);

/* Returns first<<8 | second, or RYAD_NO_MOVE.  Order is row-major, with
 * the horizontal neighbour checked before the vertical neighbour. */
uint32_t ryad_find_first_move_u8(
    uint8_t board[RYAD_BOARD_CELLS],
    const uint8_t powers[RYAD_BOARD_CELLS]);

#ifdef __cplusplus
}
#endif

#endif
