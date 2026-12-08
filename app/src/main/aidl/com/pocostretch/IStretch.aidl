package com.pocostretch;
interface IStretch {
    void destroy() = 16777114;
    String apply(double ratio, boolean stretch, String game) = 1;
    void reset() = 2;
}
