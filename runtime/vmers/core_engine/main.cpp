#include <iostream>
#include "vmlink_loader.hpp"

int main(int argc, char* argv[]) {
    std::cout << "Vmers Native Runtime Preflight v1.1\n";
    vmers::VmConfig config;
    if (argc > 1) config.rootfs_dir = argv[1];
    else config.rootfs_dir = "/data/data/com.vmers.app/vm/vm0/fs";

    vmers::VmContainerLoader loader(config);
    if (!loader.StartContainer()) {
        std::cerr << "Guest is NOT running. See the preflight report above.\n";
        return 1;
    }
    // A future backend must add an explicit readiness handshake before this
    // executable is allowed to return success.
    return 0;
}
