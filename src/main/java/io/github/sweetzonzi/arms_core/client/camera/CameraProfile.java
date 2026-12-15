package io.github.sweetzonzi.arms_core.client.camera;

/**
 * 肩后构图，以画面左上为原点。
 * @param x 右肩时机体中心横坐标占屏宽比例
 * @param y 机体中心纵坐标占屏高比例
 * @param size 站立参考高度占屏高比例
 * @param response 镜头接近目标构图的时间常数（秒）
 */
record CameraProfile(double x, double y, double size, double response) {
    static final CameraProfile WIDE = new CameraProfile(.43, .62, .44, .065);
    static final CameraProfile COMBAT = new CameraProfile(.32, .68, .64, .14);
    static final CameraProfile AIM = new CameraProfile(.26, .74, .64 / .75, .09);

    /**
     * @param height 机体参考全高（格）
     * @param fov 垂直视场角（度）
     * @return 沿视线反向的距离（格）
     */
    double distance(double height, double fov) {
        return height / (2 * size * Math.tan(Math.toRadians(fov) / 2));
    }
}
