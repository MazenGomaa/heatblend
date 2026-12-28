// A scripted libusb for usb_session_test: one camera, isochronous transfers completed from a queue of packets.
#pragma once
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace fakeusb {

using Bytes = std::vector<uint8_t>;

struct Control {
    uint8_t type, request;
    uint16_t value, index;
    Bytes data;  // what was sent (OUT requests only)
};

void reset();                                 // a new camera, all counters 0
void feed(const std::vector<Bytes>& packets);  // handed out over the queued transfers
void unplug();
void failSubmitAt(int n, int code);    // the n-th submit of a stream start (0-based) and all after it fail
void failResubmits(int n, int code);   // the next n submits made from a callback fail
void failClaim(int interfaceNumber);

size_t pendingPackets();
int queuedTransfers();
int liveTransfers();   // allocated and not freed
int openHandles();
int inits();           // libusb_init minus libusb_exit
int claimed();
std::vector<int> alts();              // alt settings of the video interface, in order
std::vector<Control> controls();
std::vector<std::string> misuse();    // what real libusb would crash on
}  // namespace fakeusb
