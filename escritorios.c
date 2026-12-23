// Cambia de escritorio en macOS. Es una app aparte para que el permiso de
// Accesibilidad sea solo suyo: no lee el teclado ni acepta otras ordenes.
//   izquierda | derecha   simula Control + flecha
//   revisar               dice si tiene permiso, sin pedirlo
#include <ApplicationServices/ApplicationServices.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static void key(CGKeyCode code, bool down, CGEventFlags flags) {
    CGEventRef e = CGEventCreateKeyboardEvent(NULL, code, down);
    if (!e) return;
    CGEventSetFlags(e, flags);
    CGEventPost(kCGHIDEventTap, e);
    CFRelease(e);
    usleep(15000);
}

int main(int argc, char **argv) {
    const char *order = argc > 1 ? argv[argc - 1] : "";
    bool allowed = CGPreflightPostEventAccess();
    if (!strcmp(order, "revisar")) {
        puts(allowed ? "ok" : "permiso");
        return 0;
    }
    bool left = !strcmp(order, "izquierda");
    if (!left && strcmp(order, "derecha")) return 2;
    if (!allowed) {
        CGRequestPostEventAccess();      // macOS muestra su aviso
        puts("permiso");
        return 1;
    }
    const CGKeyCode control = 59, arrow = left ? 123 : 124;
    const CGEventFlags held = kCGEventFlagMaskControl;
    const CGEventFlags both = held | kCGEventFlagMaskSecondaryFn | kCGEventFlagMaskNumericPad;
    key(control, true, held);
    key(arrow, true, both);
    key(arrow, false, both);
    key(control, false, 0);
    puts("ok");
    return 0;
}
