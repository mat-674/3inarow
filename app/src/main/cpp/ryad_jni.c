#include <jni.h>
#include <stdint.h>
#include "ryad_board.h"

static int copy_board(JNIEnv *env, jintArray source, uint8_t target[RYAD_BOARD_CELLS]) {
    if (source == NULL || (*env)->GetArrayLength(env, source) < RYAD_BOARD_CELLS) {
        return 0;
    }
    jint values[RYAD_BOARD_CELLS];
    (*env)->GetIntArrayRegion(env, source, 0, RYAD_BOARD_CELLS, values);
    for (uint32_t i = 0; i < RYAD_BOARD_CELLS; ++i) {
        const jint value = values[i];
        target[i] = value < 0 ? 0xffu : (uint8_t)value;
    }
    return 1;
}

static void copy_powers(JNIEnv *env, jintArray source, uint8_t target[RYAD_BOARD_CELLS]) {
    for (uint32_t i = 0; i < RYAD_BOARD_CELLS; ++i) target[i] = 0;
    if (source == NULL || (*env)->GetArrayLength(env, source) < RYAD_BOARD_CELLS) return;
    jint values[RYAD_BOARD_CELLS];
    (*env)->GetIntArrayRegion(env, source, 0, RYAD_BOARD_CELLS, values);
    for (uint32_t i = 0; i < RYAD_BOARD_CELLS; ++i) target[i] = values[i] > 0 ? (uint8_t)values[i] : 0;
}

JNIEXPORT jboolean JNICALL
Java_ru_boboba_ryad_NativeBoard_nativeHasMatch(JNIEnv *env, jclass ignored, jintArray types) {
    (void)ignored;
    uint8_t board[RYAD_BOARD_CELLS];
    return copy_board(env, types, board) && ryad_has_match_u8(board) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_ru_boboba_ryad_NativeBoard_nativeFindFirstMove(JNIEnv *env, jclass ignored,
                                                     jintArray types, jintArray powers) {
    (void)ignored;
    uint8_t board[RYAD_BOARD_CELLS];
    uint8_t power[RYAD_BOARD_CELLS];
    if (!copy_board(env, types, board)) return -1;
    copy_powers(env, powers, power);
    const uint32_t move = ryad_find_first_move_u8(board, power);
    return move == RYAD_NO_MOVE ? -1 : (jint)move;
}
