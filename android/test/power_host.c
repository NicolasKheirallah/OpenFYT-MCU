/* Each length-prefixed FYT frame comes from the Android codec. */
#include "core.h"
#include <stdio.h>
int main(void) {
    static Core c;
    core_init(&c, 0, "android-test");
    int n;
    while ((n = getchar()) != EOF) {
        while (n--) {
            int b = getchar();
            if (b == EOF) return 1;
            core_byte(&c, (uint8_t)b);
        }
        int b;
        while ((b = core_host_tx(&c)) >= 0) putchar(b);
    }
    return 0;
}
