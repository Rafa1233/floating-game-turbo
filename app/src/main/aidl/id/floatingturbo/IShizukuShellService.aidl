package id.floatingturbo;

interface IShizukuShellService {
    void destroy() = 16777114;
    String enableFreeform() = 1;
    String launchFreeform(String pkg, String cls) = 2;
}
