#include <stdio.h>
#include "native/app/movie_pace.h"
#include "native/core/movie_policy.h"
#define CHECK(x) do { if (!(x)) { fprintf(stderr, "failed: %d %s\n",__LINE__,#x);return 1; } } while (0)
int main(void)
{
    const unsigned hz[]={50,60,90,100,120}, rate[]={24,25,30,50,60};
    unsigned pairs=0;
    for (unsigned i=0;i<5;i++) for(unsigned j=0;j<5;j++) {
        const uint64_t panel=(1000000000ull+hz[i]/2)/hz[i];
        const uint64_t period=(1000000000ull+rate[j]/2)/rate[j];
        NcMovieClock clock={0};
        uint64_t last=0;
        for (unsigned k=0;k<1200;k++) {
            const uint64_t t=2000000000ull+period*k;
            CHECK(nc_movie_observe(&clock,1,period,t)==(k>=3));
            const uint64_t tick=(t/panel+1)*panel;
            const uint64_t slot=nc_movie_slot(&clock,t,tick,panel);
            if (k<3 || period<panel*3/2) { CHECK(!slot); continue; }
            CHECK(slot>=tick && slot%panel==0);
            CHECK(slot+panel/2>=clock.target && slot<=clock.target+panel/2);
            if(last) {
                unsigned lo=(hz[i]/rate[j]),hi=(hz[i]+rate[j]-1)/rate[j];
                CHECK((slot-last)/panel==lo || (slot-last)/panel==hi);
            }
            last=slot;
        }
        CHECK(!nc_movie_observe(&clock,2,period,clock.last+period));
        CHECK(clock.target==0);
        CHECK(!nc_movie_observe(&clock,2,period,clock.last+500000000));
        CHECK(!nc_movie_observe(&clock,0,0,clock.last+1));
        pairs++;
    }
    NcMovieClock c={0};
    for (unsigned i=0;i<6;i++) nc_movie_observe(&c,1,40000000,1000000000ull+40000000*i);
    CHECK(c.active);
    CHECK(!nc_movie_slot(&c,1200000000,0,0));
    CHECK(nc_movie_slot(&c,1200000000,1201000000,16666667));
    CHECK(nc_movie_slot(&c,1240000000,1241000000,8333333));
    CHECK(c.panel==8333333);
    for (unsigned i=0;i<3;i++) nc_movie_observe(&c,1,40000000,c.last+16666667);
    CHECK(!c.active);
    CHECK(nc_movie_path("\\media\\VIDEO\\intro.bik"));
    CHECK(!nc_movie_path("\\media\\video\\menu.bik"));
    CHECK(!nc_movie_path("\\media\\video\\loading.bik"));
    CHECK(!nc_movie_path("\\media\\video\\intro.xbe"));
    uint8_t h[36]={'B','I','K','i'};
    h[8]=200; h[21]=2; h[24]=224; h[25]=1; h[28]=25; h[32]=1;
    uint32_t w=0,height=0;
    CHECK(nc_movie_header(h,&w,&height) && w==512 && height==480);
    h[32]=0;
    CHECK(!nc_movie_header(h,&w,&height));
    printf("PASS %u pairs x 1200 frames + signal loss, cut, mode change, Bink header and exclusions\n",pairs);
    return 0;
}
