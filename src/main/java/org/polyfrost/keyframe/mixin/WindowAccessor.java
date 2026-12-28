//? if >1.8.9 {
package org.polyfrost.keyframe.mixin;

public interface WindowAccessor {
	int keyframeGetWidth();
	void keyframeSetWidth(int width);
	int keyframeGetHeight();
	void keyframeSetHeight(int height);
	int keyframeGetFramebufferWidth();
	void keyframeSetFramebufferWidth(int width);
	int keyframeGetFramebufferHeight();
	void keyframeSetFramebufferHeight(int height);
	int keyframeGetGuiScaledWidth();
	void keyframeSetGuiScaledWidth(int width);
	int keyframeGetGuiScaledHeight();
	void keyframeSetGuiScaledHeight(int height);
	double keyframeGetGuiScale();
	void keyframeSetGuiScale(double scale);
}
//?}
