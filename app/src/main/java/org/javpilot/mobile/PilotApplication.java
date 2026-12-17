package org.javpilot.mobile;

import android.app.Application;

public final class PilotApplication extends Application {
  AppProxy proxy;

  @Override public void onCreate() {
    super.onCreate();
    proxy = new AppProxy(this);
    Network.route = proxy::current;
  }
}
