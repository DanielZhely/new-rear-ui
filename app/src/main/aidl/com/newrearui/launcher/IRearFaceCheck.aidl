package com.newrearui.launcher;

/** A new, expiring callback for each locked sheet. Only status codes cross into Shizuku. */
oneway interface IRearFaceCheck {
    const int STOPPED = 0;
    const int LOOK = 1;
    const int OPEN_EYES = 3;
    const int CLOSER = 4;
    const int CENTER = 5;
    const int ALONE = 6;
    const int STILL = 7;
    const int FAILED = 8;
    const int MATCHED = 9;
    const int UNAVAILABLE = 10;
    const int LIGHT = 11;

    void report(int status);
}
