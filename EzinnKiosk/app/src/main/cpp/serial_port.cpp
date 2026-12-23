#include "serial_port.h"

#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <poll.h>
#include <sys/stat.h>
#include <termios.h>
#include <unistd.h>

namespace ezinn::hal {

namespace {
speed_t mapBaudrate(int baud) {
    switch (baud) {
        case 9600: return B9600;
        case 19200: return B19200;
        case 38400: return B38400;
        case 57600: return B57600;
        case 115200: return B115200;
        case 230400: return B230400;
        default: return B9600;
    }
}
} // namespace

SerialPort::~SerialPort() {
    closePort();
}

bool SerialPort::openPort(const std::string& devicePath, int baudrate) {
    closePort();
    int fd = ::open(devicePath.c_str(), O_RDWR | O_NOCTTY | O_NONBLOCK);
    if (fd < 0) {
        return false;
    }

    struct termios cfg{};
    if (::tcgetattr(fd, &cfg) != 0) {
        ::close(fd);
        return false;
    }

    ::cfmakeraw(&cfg);
    speed_t spd = mapBaudrate(baudrate);
    ::cfsetispeed(&cfg, spd);
    ::cfsetospeed(&cfg, spd);

    cfg.c_cflag |= (CLOCAL | CREAD);
    cfg.c_cflag &= ~PARENB;
    cfg.c_cflag &= ~CSTOPB;
    cfg.c_cflag &= ~CSIZE;
    cfg.c_cflag |= CS8;
    cfg.c_cflag &= ~CRTSCTS;

    cfg.c_cc[VMIN] = 0;
    cfg.c_cc[VTIME] = 1;

    if (::tcsetattr(fd, TCSANOW, &cfg) != 0) {
        ::close(fd);
        return false;
    }

    fd_ = fd;
    flushInput();
    return true;
}

void SerialPort::closePort() {
    if (fd_ >= 0) {
        ::close(fd_);
        fd_ = -1;
    }
}

void SerialPort::flushInput() {
    if (fd_ >= 0) {
        ::tcflush(fd_, TCIFLUSH);
    }
}

bool SerialPort::writeAll(const uint8_t* data, size_t len) {
    if (fd_ < 0 || !data || len == 0) return false;
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = ::write(fd_, data + sent, len - sent);
        if (n > 0) {
            sent += static_cast<size_t>(n);
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR)) {
            struct pollfd pfd{fd_, POLLOUT, 0};
            if (::poll(&pfd, 1, 500) <= 0) return false;
            continue;
        }
        return false;
    }
    ::tcdrain(fd_);
    return true;
}

int SerialPort::readExact(uint8_t* outBuf, size_t exactLen, int timeoutMs) {
    if (fd_ < 0 || !outBuf || exactLen == 0) return -1;
    size_t received = 0;
    int remainingMs = timeoutMs;
    const int stepSliceMs = 50;

    while (received < exactLen && remainingMs > 0) {
        struct pollfd pfd{fd_, POLLIN, 0};
        int waitMs = remainingMs < stepSliceMs ? remainingMs : stepSliceMs;
        int rc = ::poll(&pfd, 1, waitMs);
        if (rc < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (rc == 0) {
            remainingMs -= waitMs;
            continue;
        }
        if (pfd.revents & POLLIN) {
            ssize_t n = ::read(fd_, outBuf + received, exactLen - received);
            if (n > 0) {
                received += static_cast<size_t>(n);
            } else if (n < 0 && errno != EAGAIN && errno != EINTR) {
                return -1;
            }
        }
    }
    return static_cast<int>(received);
}

std::vector<std::string> SerialPort::probeCandidatePorts() {
    std::vector<std::string> found;
    auto tryAdd = [&found](const std::string& path) {
        if (::access(path.c_str(), R_OK | W_OK) == 0) {
            for (const auto& existing : found) {
                if (existing == path) return;
            }
            found.push_back(path);
        }
    };
    // RK3588 hotel kiosk connects K720/K750 dispenser on /dev/ttyS2 by default; probe it first.
    // Never touch /dev/ttyUSB* (reserved exclusively for FT232R / ITL Spectral Payout via com.itl.Android_REST_API).
    tryAdd("/dev/ttyS2");
    const char* prefixes[] = {"/dev/ttyS", "/dev/s3c2410_serial", "/dev/ttymxc"};
    for (const char* prefix : prefixes) {
        for (int i = 0; i < 10; ++i) {
            tryAdd(std::string(prefix) + std::to_string(i));
        }
    }
    return found;
}

} // namespace ezinn::hal
