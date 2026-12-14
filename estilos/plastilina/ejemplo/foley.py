"""Foley original, sintético, estéreo a 48 kHz; no usa grabaciones ni música."""
import math, random, struct, wave, sys
sr=48000
rng=random.Random(447)
sin, exp, tau=math.sin,math.exp,math.tau
duration=8
def strike(t, when, hz, fade, amp, sweep):
    dt=t-when
    if not 0<=dt<.7:return 0.
    return amp*(1-exp(-dt*500))*exp(-dt*fade)*sin(tau*(hz*dt+sweep*(1-exp(-dt*22))/22))
dust=[(2.29,.24,.028),(2.5,.14,.016),(3.46,.46,.020),(4.67,.50,.023),
      (5.61,.44,.021),(6.29,.31,.016),(6.93,.29,.019)]
pr=0.;lf=0.
with wave.open(sys.argv[1],"wb") as dest:
    dest.setparams((2,2,sr,0,'NONE','not compressed'))
    data=bytearray()
    for i in range(sr*duration):
        t=i/sr
        noise=rng.uniform(-1,1)
        old=pr;pr+=.29*(noise-pr)
        lf+=.021*(noise-lf)
        scratch=pr-old
        bed=lf*.008*min(1,t*6,(duration-t)*5)
        grit=0.
        for a,n,level in dust:
            k=(t-a)/n
            if 0<k<1:grit+=(.8*pr+.26*scratch)*level*sin(math.pi*k)**1.8
        water=(strike(t,1.175,630,21,.092,-290)+strike(t,1.278,940,24,.025,-140)+strike(t,1.183,216,13,.036,95))
        crack=strike(t,2.21,260,34,.046,-70)+strike(t,2.33,192,29,.025,-60)
        leaves=strike(t,6.59,515,27,.031,85)+strike(t,6.87,620,26,.023,105)
        l=bed+grit*.9+water*.84+crack*.95+leaves*.63
        r=bed*.83+grit*.83+water*.70+crack*.75+leaves*.93
        data.extend(struct.pack('<hh',round(l*32767),round(r*32767)))
    dest.writeframes(data)
