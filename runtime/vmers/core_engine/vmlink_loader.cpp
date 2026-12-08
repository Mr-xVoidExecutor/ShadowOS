#include "vmlink_loader.hpp"

#include <sstream>
#include <iostream>
#include <unistd.h>
#include <sys/stat.h>
#include <cerrno>
#include <signal.h>

namespace vmers {

namespace {
bool exists(const std::string& path) {
    struct stat st{};
    return stat(path.c_str(), &st) == 0;
}
bool executable(const std::string& path) {
    return access(path.c_str(), X_OK) == 0;
}
bool readable(const std::string& path) {
    return access(path.c_str(), R_OK) == 0;
}
}

VmContainerLoader::VmContainerLoader(const VmConfig& config) : config_(config) {}
VmContainerLoader::~VmContainerLoader() { StopContainer(); }

bool VmContainerLoader::InitializeFileSystem() {
    if (config_.rootfs_dir.empty()) {
        last_diagnostics_ = "Invalid configuration: rootfs path is empty.";
        return false;
    }
    const std::string data = config_.data_dir.empty()
        ? config_.rootfs_dir + "/data" : config_.data_dir;
    if (mkdir(data.c_str(), 0700) != 0 && errno != EEXIST) {
        last_diagnostics_ = "Cannot create guest data directory: " + data;
        return false;
    }
    return true;
}

std::string VmContainerLoader::BuildPreflightReport() const {
    const std::string root = config_.rootfs_dir;
    std::ostringstream out;
    out << "Vmers runtime preflight\n";
    out << "Rootfs: " << root << "\n";
    out << "ROM build.prop: " << (readable(root + "/system/build.prop") ? "OK" : "MISSING") << "\n";
    out << "Guest app_process64: " << (executable(root + "/system/bin/app_process64") ? "OK" : "MISSING / not executable") << "\n";
    out << "Guest linker64: " << (executable(root + "/system/bin/linker64") ? "OK" : "MISSING / not executable") << "\n";
    out << "Host /dev/binder: " << (exists("/dev/binder") ? "present" : "missing") << "\n";
    out << "Host /dev/hwbinder: " << (exists("/dev/hwbinder") ? "present" : "missing") << "\n";
    out << "Host /dev/vndbinder: " << (exists("/dev/vndbinder") ? "present" : "missing") << "\n";
    out << "Host /dev/kvm: " << (exists("/dev/kvm") ? "present" : "missing") << "\n\n";
    out << "BOOT BLOCKED: this source tree does not contain a QEMU/KVM Android VM backend, "
           "a working Linux namespace/chroot isolation layer, Android Binder device setup, "
           "guest init/service orchestration, or a SurfaceFlinger/HWC graphics bridge.\n";
    out << "Executing guest app_process64 directly from the host cannot boot a complete "
           "Android system. No guest process was launched and no VM is running.\n";
    out << "Required next backend: Android Emulator/QEMU on a hardware-virtualized host, "
           "or a fully provisioned Android container host with kernel and graphics integration.";
    return out.str();
}

bool VmContainerLoader::StartContainer() {
    if (is_running_ && guest_pid_ > 0 && kill(guest_pid_, 0) == 0) return true;
    if (!InitializeFileSystem()) {
        std::cerr << "[Vmers] " << last_diagnostics_ << std::endl;
        return false;
    }
    last_diagnostics_ = BuildPreflightReport();
    std::cerr << "[Vmers] " << last_diagnostics_ << std::endl;
    // Fail closed: never claim boot success without Android services and a
    // verified in-guest readiness handshake.
    is_running_ = false;
    guest_pid_ = -1;
    return false;
}

std::string VmContainerLoader::GetRuntimeDiagnostics() const {
    return last_diagnostics_.empty() ? BuildPreflightReport() : last_diagnostics_;
}

void VmContainerLoader::StopContainer() {
    is_running_ = false;
    guest_pid_ = -1;
}
} // namespace vmers
