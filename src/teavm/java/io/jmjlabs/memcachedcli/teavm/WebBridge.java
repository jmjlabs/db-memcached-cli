package io.jmjlabs.memcachedcli.teavm;

import io.jmjlabs.memcachedcli.demo.DemoEngine;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

public final class WebBridge {
    private WebBridge() {}

    @JSFunctor
    public interface DispatchFn extends JSObject {
        String apply(String requestJson);
    }

    @JSBody(params = {"fn"}, script = "window.jmjDemoDispatch = fn;")
    private static native void registerDispatch(DispatchFn fn);

    public static void main(String[] args) {
        DemoEngine engine = new DemoEngine();
        registerDispatch(engine::dispatchJson);
    }
}
