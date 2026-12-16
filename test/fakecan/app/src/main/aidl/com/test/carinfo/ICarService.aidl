package com.test.carinfo;
import com.test.carinfo.ICarCallback;
interface ICarService { int getOutsideTemp(); String getFuelLevel(); boolean isHandbrake(); void registerCallback(ICarCallback cb); void setLight(int on); }
