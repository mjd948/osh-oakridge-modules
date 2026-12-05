/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.diagnostics.health;

import java.util.Arrays;

/**
 * Bounded {@code O(1)}-memory streaming quantile estimator implementing the Jain &amp; Chlamtac (1985)
 * P<sup>2</sup> piecewise-parabolic algorithm (5 markers, zero raw sample buffering).
 */
public final class P2QuantileEstimator {

    private final double p;
    private final double[] q = new double[5];
    private final double[] n = new double[5];
    private final double[] np = new double[5];
    private final double[] dn = new double[5];
    private long count;

    public P2QuantileEstimator(double quantile) {
        if (!Double.isFinite(quantile) || quantile <= 0.0 || quantile >= 1.0) {
            throw new IllegalArgumentException("quantile must be strictly between 0 and 1: " + quantile);
        }
        this.p = quantile;
        reset();
    }

    public void reset() {
        this.count = 0L;
        Arrays.fill(q, 0.0);
        for (int i = 0; i < 5; i++) {
            n[i] = i + 1;
        }
        np[0] = 1.0;
        np[1] = 1.0 + 2.0 * p;
        np[2] = 1.0 + 4.0 * p;
        np[3] = 3.0 + 2.0 * p;
        np[4] = 5.0;

        dn[0] = 0.0;
        dn[1] = p / 2.0;
        dn[2] = p;
        dn[3] = (1.0 + p) / 2.0;
        dn[4] = 1.0;
    }

    public void accept(double x) {
        if (!Double.isFinite(x)) {
            return;
        }
        if (count < 5L) {
            q[(int) count] = x;
            count++;
            if (count == 5L) {
                Arrays.sort(q);
                for (int i = 0; i < 5; i++) {
                    n[i] = i + 1;
                }
                np[0] = 1.0;
                np[1] = 1.0 + 2.0 * p;
                np[2] = 1.0 + 4.0 * p;
                np[3] = 3.0 + 2.0 * p;
                np[4] = 5.0;
            }
            return;
        }

        count++;
        int k;
        if (x < q[0]) {
            q[0] = x;
            k = 0;
        } else if (x < q[1]) {
            k = 0;
        } else if (x < q[2]) {
            k = 1;
        } else if (x < q[3]) {
            k = 2;
        } else if (x <= q[4]) {
            k = 3;
        } else {
            q[4] = x;
            k = 3;
        }

        for (int i = k + 1; i < 5; i++) {
            n[i] += 1.0;
        }
        for (int i = 0; i < 5; i++) {
            np[i] += dn[i];
        }

        for (int i = 1; i <= 3; i++) {
            double d = np[i] - n[i];
            if ((d >= 1.0 && (n[i + 1] - n[i]) > 1.0)
                    || (d <= -1.0 && (n[i - 1] - n[i]) < -1.0)) {
                int sign = d >= 0.0 ? 1 : -1;
                double qParabolic = parabolic(i, sign);
                if (q[i - 1] < qParabolic && qParabolic < q[i + 1]) {
                    q[i] = qParabolic;
                } else {
                    q[i] = linear(i, sign);
                }
                n[i] += sign;
            }
        }
    }

    private double parabolic(int i, int d) {
        double denom = n[i + 1] - n[i - 1];
        if (denom == 0.0) {
            return q[i];
        }
        double term1 = (n[i] - n[i - 1] + d) * (q[i + 1] - q[i]) / (n[i + 1] - n[i]);
        double term2 = (n[i + 1] - n[i] - d) * (q[i] - q[i - 1]) / (n[i] - n[i - 1]);
        return q[i] + (d / denom) * (term1 + term2);
    }

    private double linear(int i, int d) {
        return q[i] + d * (q[i + d] - q[i]) / (n[i + d] - n[i]);
    }

    public double targetQuantile() {
        return p;
    }

    public long count() {
        return count;
    }

    public boolean isEmpty() {
        return count == 0L;
    }

    public double quantile() {
        if (count == 0L) {
            return 0.0;
        }
        if (count < 5L) {
            double[] small = Arrays.copyOf(q, (int) count);
            Arrays.sort(small);
            if (small.length == 1) {
                return small[0];
            }
            double idx = p * (small.length - 1);
            int lo = (int) Math.floor(idx);
            int hi = (int) Math.ceil(idx);
            if (lo == hi) {
                return small[lo];
            }
            double frac = idx - lo;
            return small[lo] + frac * (small[hi] - small[lo]);
        }
        return q[2];
    }

    public P2QuantileEstimator copy() {
        P2QuantileEstimator copy = new P2QuantileEstimator(p);
        copy.count = this.count;
        System.arraycopy(this.q, 0, copy.q, 0, 5);
        System.arraycopy(this.n, 0, copy.n, 0, 5);
        System.arraycopy(this.np, 0, copy.np, 0, 5);
        System.arraycopy(this.dn, 0, copy.dn, 0, 5);
        return copy;
    }
}
