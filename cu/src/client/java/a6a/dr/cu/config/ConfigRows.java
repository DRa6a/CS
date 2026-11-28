package a6a.dr.cu.config;

import a6a.dr.client.CuClient;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 配置页里通用的三种行控件：开关、循环取值、滑块。
 *
 * <p>控件往哪个屏幕上加由调用方给（{@code adder} 一般是 {@code this::addRenderableWidget}），
 * 这样两个配置页可以共用同一套样式，而不用各自复制一遍。</p>
 */
final class ConfigRows {
	private ConfigRows() {
	}

	static void toggle(Consumer<AbstractWidget> adder, int x, int y, int w, String name, boolean value,
					   String onText, String offText, Consumer<Boolean> setter) {
		final boolean[] state = {value};
		Button button = Button.builder(toggleLabel(name, state[0], onText, offText), b -> {
			state[0] = !state[0];
			setter.accept(state[0]);
			b.setMessage(toggleLabel(name, state[0], onText, offText));
			CuClient.config.save();
		}).bounds(x, y, w, 20).build();
		adder.accept(button);
	}

	static void cycle(Consumer<AbstractWidget> adder, int x, int y, int w, String name, String[] values,
					  String current, Function<String, String> formatter, Consumer<String> setter) {
		final int[] index = {Math.max(0, Arrays.asList(values).indexOf(current))};
		Button button = Button.builder(Component.literal(name + "：" + formatter.apply(values[index[0]])), b -> {
			index[0] = (index[0] + 1) % values.length;
			setter.accept(values[index[0]]);
			b.setMessage(Component.literal(name + "：" + formatter.apply(values[index[0]])));
			CuClient.config.save();
		}).bounds(x, y, w, 20).build();
		adder.accept(button);
	}

	static void slider(Consumer<AbstractWidget> adder, int x, int y, int w, String name, float min, float max,
					   float value, Function<Float, String> formatter, Consumer<Float> setter) {
		adder.accept(new FloatSlider(x, y, w, 20, name, min, max, value, formatter, v -> {
			setter.accept(v);
			CuClient.config.save();
		}));
	}

	static Component toggleLabel(String name, boolean on, String onText, String offText) {
		return Component.literal(name + "：" + (on ? onText : offText));
	}

	/** 0~1 滑块，映射到 [min,max] */
	static final class FloatSlider extends AbstractSliderButton {
		private final String label;
		private final float min;
		private final float max;
		private final Function<Float, String> formatter;
		private final Consumer<Float> setter;

		FloatSlider(int x, int y, int w, int h, String label, float min, float max, float value,
					Function<Float, String> formatter, Consumer<Float> setter) {
			super(x, y, w, h, Component.literal(label), (value - min) / (max - min));
			this.label = label;
			this.min = min;
			this.max = max;
			this.formatter = formatter;
			this.setter = setter;
			updateMessage();
		}

		private float actual() {
			return min + (float) this.value * (max - min);
		}

		@Override
		protected void updateMessage() {
			if (this.formatter == null) return;
			setMessage(Component.literal(this.label + "：" + this.formatter.apply(actual())));
		}

		@Override
		protected void applyValue() {
			if (this.setter != null) this.setter.accept(actual());
		}
	}
}
