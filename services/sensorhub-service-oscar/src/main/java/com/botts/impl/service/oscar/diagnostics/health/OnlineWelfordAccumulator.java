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

/**
 * Bounded {@code O(1)}-memory Welford online mean, variance, min, max, and Fano-ratio
 * accumulator supporting numerically stable single-sample updates and Chan's parallel merge.
 */
public final class OnlineWelfordAccumulator {

    private long count;
    private double mean;
    private double m2;
    private double min = Double.POSITIVE_INFINITY;
    private double max = Double.NEGATIVE_INFINITY;

    public OnlineWelfordAccumulator() {
    }

    public OnlineWelfordAccumulator(long count, double mean, double m2, double min, double max) {
        if (count > 0L && Double.isFinite(mean) && Double.isFinite(m2)) {
            this.count = count;
            this.mean = mean;
            this.m2 = Math.max(0.0, m2);
            this.min = Double.isFinite(min) ? min : mean;
            this.max = Double.isFinite(max) ? max : mean;
        }
    }

    public void accept(double value) {
        if (!Double.isFinite(value)) {
            return;
        }
        count++;
        double delta = value - mean;
        mean += delta / count;
        double delta2 = value - mean;
        m2 += delta * delta2;
        if (value < min) {
            min = value;
        }
        if (value > max) {
            max = value;
        }
    }

    /**
     * Merges another accumulator into this instance using Chan's parallel Welford algorithm.
     */
    public void merge(OnlineWelfordAccumulator other) {
        if (other == null || other.count <= 0L) {
            return;
        }
        if (this.count <= 0L) {
            this.count = other.count;
            this.mean = other.mean;
            this.m2 = other.m2;
            this.min = other.min;
            this.max = other.max;
            return;
        }
        long total = this.count + other.count;
        double delta = other.mean - this.mean;
        this.mean += delta * ((double) other.count / (double) total);
        this.m2 += other.m2 + delta * delta * ((double) this.count * (double) other.count / (double) total);
        this.count = total;
        if (other.min < this.min) {
            this.min = other.min;
        }
        if (other.max > this.max) {
            this.max = other.max;
        }
    }

    public void reset() {
        count = 0L;
        mean = 0.0;
        m2 = 0.0;
        min = Double.POSITIVE_INFINITY;
        max = Double.NEGATIVE_INFINITY;
    }

    public OnlineWelfordAccumulator copy() {
        return new OnlineWelfordAccumulator(count, mean, m2, min, max);
    }

    public long count() {
        return count;
    }

    public boolean isEmpty() {
        return count == 0L;
    }

    public double mean() {
        return count > 0L ? mean : 0.0;
    }

    public double m2() {
        return m2;
    }

    /** Population variance ({@code m2 / count}). */
    public double variance() {
        return count > 0L ? Math.max(0.0, m2 / (double) count) : 0.0;
    }

    /** Unbiased sample variance ({@code m2 / (count - 1)}). */
    public double sampleVariance() {
        return count > 1L ? Math.max(0.0, m2 / (double) (count - 1L)) : 0.0;
    }

    public double stdDev() {
        return Math.sqrt(sampleVariance());
    }

    public double min() {
        return count > 0L ? min : 0.0;
    }

    public double max() {
        return count > 0L ? max : 0.0;
    }

    /**
     * Computes the Poisson Fano factor ({@code sampleVariance / mean}), which is approximately
     * {@code 1.0} for healthy Poisson radiation counting, {@code > 3.0} under HV arcing/noise,
     * and {@code < 0.15} for stuck or dead scaler channels.
     */
    public double fanoRatio() {
        if (count < 2L || mean <= 1e-9) {
            return 0.0;
        }
        return sampleVariance() / mean;
    }
}
