#pragma once

#include <string>
#include <vector>

namespace vmers {

struct VmConfig {
    std::string vm_id = "vm0";
    std::string rootfs_dir;
    std::string data_dir;
    int display_width = 1080;
    int display_height = 2400;
    int display_dpi = 420;
    bool enable_root = true;
    bool enable_gles_hw = true;
};

// The current source is a rootfs preflight, not a hardware VM.
class VmContainerLoader {
public:
    explicit VmContainerLoader(const VmConfig& config);
    ~VmContainerLoader();

    bool InitializeFileSystem();
    bool StartContainer();
    void StopContainer();

    int GetGuestPid() const { return guest_pid_; }
    std::string GetRuntimeDiagnostics() const;

private:
    std::string BuildPreflightReport() const;

    VmConfig config_;
    int guest_pid_ = -1;
    bool is_running_ = false;
    std::string last_diagnostics_;
};

} // namespace vmers
