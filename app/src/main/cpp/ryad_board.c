#include "ryad_board.h"

#include <stddef.h>

int ryad_swap_makes_match_u8(
    uint8_t board[RYAD_BOARD_CELLS],
    const uint8_t powers[RYAD_BOARD_CELLS],
    uint32_t first,
    uint32_t second) {
    if (first >= RYAD_BOARD_CELLS || second >= RYAD_BOARD_CELLS || first == second) {
        return 0;
    }
    const uint32_t row_a = first / RYAD_BOARD_SIDE;
    const uint32_t row_b = second / RYAD_BOARD_SIDE;
    const uint32_t col_a = first % RYAD_BOARD_SIDE;
    const uint32_t col_b = second % RYAD_BOARD_SIDE;
    const uint32_t row_delta = row_a > row_b ? row_a - row_b : row_b - row_a;
    const uint32_t col_delta = col_a > col_b ? col_a - col_b : col_b - col_a;
    if (row_delta + col_delta != 1) {
        return 0;
    }
    const uint8_t a = board[first];
    const uint8_t b = board[second];
    if (a == 0xffu || b == 0xffu) {
        return 0;
    }
    if (powers != NULL && (powers[first] != 0 || powers[second] != 0)) {
        return 1;
    }
    if (a == b) {
        return 0;
    }
    board[first] = b;
    board[second] = a;
    const int hit = ryad_has_match_u8(board);
    board[first] = a;
    board[second] = b;
    return hit;
}

uint32_t ryad_find_first_move_u8(
    uint8_t board[RYAD_BOARD_CELLS],
    const uint8_t powers[RYAD_BOARD_CELLS]) {
    for (uint32_t row = 0; row < RYAD_BOARD_SIDE; ++row) {
        for (uint32_t col = 0; col < RYAD_BOARD_SIDE; ++col) {
            const uint32_t index = row * RYAD_BOARD_SIDE + col;
            if (col + 1 < RYAD_BOARD_SIDE &&
                ryad_swap_makes_match_u8(board, powers, index, index + 1)) {
                return (index << 8) | (index + 1);
            }
            if (row + 1 < RYAD_BOARD_SIDE &&
                ryad_swap_makes_match_u8(board, powers, index, index + RYAD_BOARD_SIDE)) {
                return (index << 8) | (index + RYAD_BOARD_SIDE);
            }
        }
    }
    return RYAD_NO_MOVE;
}
