.text
.align 2
.global ryad_has_match_u8
.type ryad_has_match_u8, %function

// int ryad_has_match_u8(const uint8_t board[64])
// x0 = board, w0 = result. Empty cells are 0xff.
ryad_has_match_u8:
    mov     x1, #0                  // row
1:  cmp     x1, #8
    b.ge    5f                      // rows done, scan columns
    mov     x2, #0                  // column
2:  cmp     x2, #6                  // a row has six possible triples
    b.ge    4f
    lsl     x3, x1, #3              // row * 8
    add     x3, x3, x2              // first index
    ldrb    w4, [x0, x3]
    cmp     w4, #255
    b.eq    3f
    add     x6, x3, #1
    ldrb    w5, [x0, x6]
    cmp     w4, w5
    b.ne    3f
    add     x6, x3, #2
    ldrb    w5, [x0, x6]
    cmp     w4, w5
    b.eq    8f
3:  add     x2, x2, #1
    b       2b
4:  add     x1, x1, #1
    b       1b

5:  mov     x1, #0                  // column
6:  cmp     x1, #8
    b.ge    11f
    mov     x2, #0                  // row
7:  cmp     x2, #6
    b.ge    10f
    lsl     x3, x2, #3              // row * 8
    add     x3, x3, x1              // first index
    ldrb    w4, [x0, x3]
    cmp     w4, #255
    b.eq    9f
    add     x6, x3, #8
    ldrb    w5, [x0, x6]
    cmp     w4, w5
    b.ne    9f
    add     x6, x3, #16
    ldrb    w5, [x0, x6]
    cmp     w4, w5
    b.eq    8f
9:  add     x2, x2, #1
    b       7b
10: add     x1, x1, #1
    b       6b

8:  mov     w0, #1
    ret
11: mov     w0, #0
    ret
.size ryad_has_match_u8, .-ryad_has_match_u8
.section .note.GNU-stack,"",%progbits
