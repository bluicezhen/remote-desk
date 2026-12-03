package com.example.rdp;

import android.graphics.Bitmap;

/**
 * 协议客户端写帧的目标缓冲。
 */
interface FrameTarget {

    /** 取得指定尺寸的位图；尺寸变化时由实现方负责重新分配。 */
    Bitmap bitmapFor(int width, int height);

    /** 与界面绘制互斥的锁。 */
    Object lock();
}
