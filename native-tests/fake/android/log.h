// Host stand-in for Android's log: nothing is printed.
#pragma once
enum { ANDROID_LOG_INFO = 4, ANDROID_LOG_ERROR = 6 };
inline int __android_log_print(int, const char*, const char*, ...) { return 0; }
