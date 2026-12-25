package io.github.yuroyami.kiteffmpeg

/**
 * Eight pictures of a spatial video (#560): the test pattern `testsrc2` for the left eye and its mirror image for the right one,
 * as MV-HEVC in MP4. x265 4.1 encoded them with two views, and FFmpeg 9.1 wrote the file.
 * The message that says which eye sees which view is in the decoder configuration too, as in the files of an iPhone.
 */
internal object SpatialContractMedia {
    /** The checksum that the `ffmpeg` program 9.1 gives for the first seven pictures of each eye, with `-map 0:v:vpos:left -f framecrc`. */
    val left: List<Long> = listOf(0x618fad51, 0xb545b241, 0x8e07b976, 0x3c89acfc, 0x0fe4a9a7, 0xe275acb2, 0x22f8c7ab)
    val right: List<Long> = listOf(0x5b27b1ac, 0x0fedad77, 0xee83c0e8, 0x4fa5ac34, 0xf02aa9af, 0xdb31b25d, 0xad45cdf2)

    /** The file with the message beside its pictures only, where FFmpeg's own muxer leaves it. */
    val withoutEyesInTheHeader: ByteArray by lazy {
        val message = intArrayOf(0x4E, 0x01, 0xB0).map { it.toByte() }
        val header = mp4.indices.last { at -> at + 3 <= mp4.size && message.indices.all { mp4[at + it] == message[it] } }
        mp4.copyOf().also { it[header + 2] = 0xAA.toByte() }
    }

    val mp4: ByteArray by lazy {
        decodeBase64(
            "AAAAHGZ0eXBpc29tAAACAGlzb21pc28ybXA0MQAAAAhmcmVlAAAju21kYXQAAAAJTgGwBAQNABCAAAAAC04BsgYAU2ACACCAAAAALU4BsybggBACAAADAAAD" +
            "AABACAUAlQAAJFgBAZQABRiwCSgIBdQAADlgHCpggAAAAAZOAbQBS4AAAAY0KAGjzYC2qo1v29SoT+X1pgzUm3gi5KfqJQdU5eNVDfR9ZvdQt2qUKC1iPjQv" +
            "HUxECPhtSIrXSFg6GDVVlR27zk9WRZdzwy8cTFI05Hl2Xc6dNZ97nM/SUDf8P/NTyLFm+hAgdTaVsrCCo82LVJhV5gH1AFJrIdtzgbUMlNpj463JX17p36Ow" +
            "A/E7YW9b4HPe0GkLhNd/+qCi7UnTOePGEniOFaQEJGt6ynDVu2q+4DbdMmOW1oYDroSsjozCYPgt/I3oWogjVoIDJHhfgDZsRXC0PO93W0qiC0ufiWrZPKgG" +
            "3ttxYMWis+++3mHH3MGf6pDHqYCHrDVlNqjTHhfcq19kOLfYucQ7/PQXq6BLHt34zqLkdIM/iyzegRG0v8xhR9vNF5LDlKkGcVIw1w45+AEXQLTkU3xn24aj" +
            "2qqX36YVoGa4nFmCS41cSC3DgqCt4sSIqpAeZZT/dOJVjOVZ0xun6nzjGxiTkUbQks8zWGz6C2IbYTjJB5+22G6e/l/+wJ0EQC+Q8+u2GuI6BIR4Fh/wKBD4" +
            "Y/KesbJbDq7xfjxDcG22sdn6jinWycyqDH3U4xjrp+botxG5uxr4BniqvC230+fZuoBQflqSAmhFjTGgwQrpHSaoSyrpy9Qec/rpTXOZXJPBdlmKNqj2fBY4" +
            "dr1NtoT6EGKeMCreYWb5NzdwxS0Ee+PWG4Nn14Gk79Z0N3Mff7fqgF/hyljS27hPJV+WTb1DNUVco9s4pRPKuv9rJ0D2DqUZbBnqvIiJ1Lm+7wIoLBjHfRb2" +
            "tswm1DHVYg2Dua6K6JDiieBBZQQEqm2GSoBds6Tdx8z6NNSnEOX4ZCX8eK1cQJy24v4Z1+DyD+4vk0Jsl2fiDX7zLSJ/kkd9zwf93D9aPaMK7Uo54Ti16/Jh" +
            "N6roONRugr4AUVw8dtnhz0/MqJW3fEIX6ufJ6eJpRgdTKmCmsWzx2W6NchX8qRK3CivukYQhwNRRnwb5vcRyGb+rqwMchjN38un7tQaAHOI+DM8QswNQi7o5" +
            "xa+z+7qNG4WGqkmZfGpVO2F444Z74CRbdf+C/OVFwHtAIailejzE9SC/EPPGnbrvV6lqTaOnqTdJL4GhnbI4NOHCPBXajvH16YgVJAQXZE3E6uZHd+1uBGaD" +
            "XJ/Q9mVjIToq/CVo92z6iySgCeJdhbLuG1f9v/EIOYL7t2ccxu+rKgwKaLJXqgeKO9OtjH+DhErWDmwoXj8wd/pjwG2Ftf9/cyMdnjMLaCQBR3T2tRXpbnqt" +
            "dpTJ4MwnlZHN9hPAxaqcUdGY0uyB3l1buYuGf+sPHUxnKrXi4DA0n9kThP3DDYUQrRE5tiWBxj6AkXRBoQw711H1RLAOcmLTwHyo9u7FuBpMyIUaphczH7O4" +
            "TmzuWTGkglOhAQDs4GIIIsXj6B3pKG/NPXWeGdDwrcw1OstMQVVbM9M7W5rCo7BftIz+gPusa41E03GtHXPw8ueIYXFvvDTUxfG1lnY614hiqUwbopl0to/x" +
            "holaHXMBTiARBbPaCZ92e/QbS7WtMoZZR1/tkp2q8A+zAPdbRCf1zJuDICjeKhVRv5kfme9OGPq3l3so3dm9C4Qo5hV4rxeqMgBJHS/pO9UT3x9dpay6sxwZ" +
            "7jkez0JgFLwi9R+ebifgZMTdKSp7PRrUwvgQz55gawg344i4vA7SvkdtBHaqxQSOIiM/58JPRW8ok0QE5p1yHz5Kl5DRas8ztEfmPjDCiusXm1wOpUjksWcn" +
            "6CbdyRBoZhk1RiQ9lIXDgX2r+S+uYdU6ipRSk1cmccCEZEuhNrkp/UACZuf3wZw10FDk/sFS/HlBj5ayyMYX7t2xh3ZVEaV45J0g9EKcJ/zIUNrqyHia/vNi" +
            "rBkqG197AxRkqXP5mmFO6ogD7qPnpiYyqSMLno3joZnMU86c98ZzUe0R0+w3zWCIQXBOyOxEjn00z2fJAzlkKhuCOd/NTl55BJWxVrz8xAlP3WVu5FblXnUr" +
            "FQ5wbwL1mJuOFlT8XZsx8BD5aYsKgw+0CMjOJTyW3GaAVhGpRQlW4+/sEESwPXvsR+wZhOl+jRIhqH694HbRrpamXaUgaUfGgXXx/r0+8q3s0i/ULNbwRO0a" +
            "QxsYImQd1FtQwvbrgAAABjooCZCAMzatyaeOg5kcenKiLJlZzzyK/8tQkQj/ud1YpMjdjGtquX0aTSLjwHuPTgLreC5L0DEipnDfj5nolGik+ab79po9ruQ/" +
            "sRlMm1N35KrAWsMgCkNs9uiBSl71Z/G/lAw3UptQhL8P9nM3gC1uJ9nsjvf/qO2Hmf4CBJXtd+WaOXsAhoTNwhEHNdMij2paRq1Lxq0tsaMNDtUYu02AnEP/" +
            "tZT4yhYerM1s9G3Ddna2/2qogpcu4/jeHnhEXSEIclYrLiKR94Tlo/n78Un4Q9vDtiKuFr5D1QQRGO/XlItJeZ7ZOG52AcDYcucpIXsh/uAM01cvNvd73ieo" +
            "ZdvPfyuVCHHs4LFDT+U/G0g63p3RBnD6MdfKMuMZFAJRaYvnpGAOwxMqt9m7QE2HG5zdVkRj9rusvH7K/250LSN9IHJuIkRe9i7HIFsHudCKP0WY2yIh4MIg" +
            "vPGk9/IUSZKbWBAOYzlQivEWJ46x9AsBYzadD9zHpzfDmGgtxr4S5TDK/lvzhRFzwqJOoqO074RltnBEBToLuBjT9f7j88iuei/MGkU5+5KnQEqXo1GoTEr+" +
            "sbOwp4VozLa5C5/qrCrJfIbDEDJv6auAnFpTdElclwp8RcPr58t3KUSbnLswxt6Zz65HaxfvRYv5wqaOiTuEUhWv/rz/cYkqjtqIBP5AD6il6sjLD2F3kxKW" +
            "K1jC6OM1B1tKgA8/Tqx5qv0jAF76pAStklturAgecXdlI4c+lqHasXDys1+u92rEDeL4tW77OgtLgbUkHjO9BS60SuuLtlv6B96oJ0Ci0ljau9nrNYMzRx2C" +
            "MKUns5XJ4qLW3s+DRj4rJ2LqGp19rn2OD6kJTV8OVpN2L3csN4uPlbEyibvdrGjh7UZ7DqEhBVM508VRBHnx58MNCYXFeptiwFsm7FvxzkL8AAKtnGkLxngf" +
            "cRgD2KbmVfC3WJYYA94XCXVHgz1T6l0Cm4fdLiA2AazAaj8yT7CuSaZVrBnJnUdlDXT3A9Rkt5+iCOFe7rRu8pd1UJX00ahe0Ba8I+nRDA9oPrtozSFROuuU" +
            "hfETfqn2R/BGjnum2euKstG0vPP4iU68iYiypG1M9BttUg35LhUcrh7J6ufCdAAVfyi83+vzKj6n/G87mSA+dh5VfJfOdtDsEO291SGlYfbVaehb0CNO/QSQ" +
            "mW/vaHW3ZdKnSJ57E65XMTszDFhsA/8uVI7noiHvQf3tYt2U0L7PRZfWAauuOZLSpGpP64L59WJA4+SJ9u9dseTOU9SZPvDX+mRk8ii7VboaAzJKqu5bH+3F" +
            "HyTeYImzU3xNPZNosLOrZtenZvd+AZ9y+Sqgymo2u0bzjaHEmSrjm4M1g84ZIRk16L+45FD15IiuLg7FQv2xxutlQF4xR9ezcScoOEI7d12UzKJgOniBDC4b" +
            "pFm1dmHN5ugru8YRtj0ejYHRbyZwDmS2LotGUBTMBsekMwQl+3jecS58+2/faT6RQbVLGnAyWStX4sx6YKLsHVdIBEuqaUHun+okmp7McrL0c7x5Pd8pBhqV" +
            "tViqZaYB0Z0I5bR5Obr2cOV+G0JUURqi/ARgPWFQMu3afOTpcylbtq2KOeBYe0aKU4hKplLhoIKfgB/yteJwPX8ATnGz/isNBg1jBpk1EfO1FiMxNhc/9g5I" +
            "Q9FzVO9JqUB3/GSkBb1Y99Rc1Zxy6Pcehd2x/Ew5jYIwrvcqgvKD08O5yLHK0jtVsOpMnjWI3dd2MHEwJXavi086vxdmL94MCM9psOLZ+shGvAycqhAG6j61" +
            "FdO2C9/NryxKA2fjDhrsao4evQZyL72FReg9EWmyOIuBJsbN+wM4e7Qp1bF/VJBOf4ELt7X3RvEei8nPHmQ0nTqcYecSBwf85P3wikwnPD8HS62qjVrt+msw" +
            "qxK2L1MWWnP7gl7F15XQyQy3oF9/oB5q418wj3BCVWU3MUUleAStMNdNiDCsEZlgIK8ppE4f+cf339VrEdq5rfGAT0UL4xCoAJoRMddGmwH6L+PCuKuoxHJg" +
            "miPy+vpGsBuXQEB9rWiGqeX/mzpRUzK1Fl2QsVFmfkGZuqRh7TFpriPHUC14nv4ZdApU1spR+x1eYUYGuP86uHOsjgmBq252ovYH5D55SXIZAAACSQIBxAZX" +
            "4QxjEC+/+jOXfNaUFK6VuP/6DmS7AJof+iN1fD4EedoyQtuxrXXzJwfi59NWN+X5nE17322cXxE4y+66qXrhCNp0tXw1b2dyxzCikJzCbP/3wHbdpZeednpt" +
            "CTGdDxKfSPWz5lr5APak+SocpdhOLpJXG0ln9EX/NI//+ROjs4EWQDvV0XAodJqF1/IPRA1fk06xecFqo+OKA2g9ZpI6dCp9h4yzzBQ6NVRcf+UdPtbsnHFt" +
            "QccuXzDXERoiwRdfXV+71CuKZple+F/xpLY/Lw/rlVh/dTsvDT61hEz98dwDyInkhF/I37h77UgkZ0kSQiPLwGmaRkDss5+PcDqDx2O+lYKpnH/83oyefTs1" +
            "QB9/pLpvpBrfsKH0nDi5g8FWNGBu2F1X2q48CPF/yrTD5FHSUMg+3jyf8QP1I+dkdk2OgVTEtMHuBtxNL7kWn6BczuWs8w8AzUXPTJmM4BE+ewxGAEDxZ8zD" +
            "6HqIhhXQTMK44VCaMXfxEvD52f3rSr2M1pCxiT2EA6GqLmVUKnIqwNNMvGJp3qHNWz590uthEhmKG3Qcx+ukjzHLlBDMETuwQhY08sqfseA/wzJDxKfGhuG4" +
            "dIpfdQFTad7rCNaAGhOvjDdyBsS27v/DSyo9ZGxcdfjVhSPi3HUZUd0ByhWFXbOwQMYXKRCNGjK84EvQzVenqMJMGyyqSpc8AE9looz3A1BMmeQs7t3bBfEM" +
            "sqDkwtQ5J9fJcySSZhIOEEH5V46CcZ4j2t8dXaeHbkRvbPl0yV0haAAAAkQCCaEBlf1YxKtuT7CYurVlQ4PQOrQqPYqenrB0dtNeewJ7p3zJiMYCz5KzObC8" +
            "FzG3n7BgiJc2ySTZj/i0rjwnIHWq7xvYgytqQApjdHYYZ6/39Ld0cpGCCD2pJ0eWR0Wt62s77fXVHOp1BfirqHLdyTcHIP32oWiiacPoH7SkmZhZ8CAbJV0N" +
            "12V3tAOSTxLzJH9Lv3DOgFqc4yeekqeepMvSTdu9aVUvK49vfEob/CYjTKMWwze1IU/Nf5nXkM3uv6iEPKE8DRrghrZamU0gmNE/hpkWldnrR1h7DCDXf8/+" +
            "CLS8FzdGNOnPcgknoyNZjzHKOuDHrlEO6F23O47C2FamAZKYEc/tJwO1jtMdsXZ7SRE7lqcwoj6LZMyRNDKwkevMwy2tkz3vyyZ0cnUOkGwnm4HXy9Fyp5vh" +
            "AVL+fCAiwBNmVWOEpTu4DdBGveLl6p7Y5L3sCm8oQ8MrPmKDUFqFG8uKc/Hu9/ve8LGvfAnR//IlTjxVcmVCdRBufdWWoLPZGU3ecS8cmfvyTm2aRRTuctkW" +
            "AmkYT3ci3NL8LmgYHSenyK8V+2ogiqI0mTurrk5cW7+2nwRxdL5QsCpfmd7v+y2xRZqbiXNlxroQFr6Y7wwQ0o/sHT7800cNeT35ikk4J0ZGF8Unsi8VOdIt" +
            "Z5CtjxR3rRD9U6NRnvqkNlCGTD2HkUj9AlDUw25JjM335KTnEoDPMYtN89yypWGvdcwy8yJG4g4iBjRq5Jf9+jYX0lSANpt+WaW9+qeuqptZGkEgAAAA4AIB" +
            "yBEl+GOQ/qClUG2H9SxoqMjt9RxpteW7RXuSsrmn8C56s5cBXeSgvQufQdRaCusP9YblteHqIHTC32zKe7lRln72aUTXTEymxqnHUIrHCqF7B9bWeeviCE7M" +
            "swu+d/MXAVP4obCmpr7EZlhugzeNkoQ455f1cIHjT6uMXPP2FyOD+I97oN17WOsi5PwoZ6Nq5Cmyt6gD5b754AK9DYLgMIuxJjzLNzhgk8n3fcfxWZU9vmLi" +
            "4R4s4CYuzCPQOEdnt/pzAAcH0s3eqTR7uR0okhvWgJB3R1+B8ahy0AteAAABVgIJogRJf0ixyP6KA3Abu0gh6NiFO1foJ3745IdDuJW5dpkPkt1jeaNR3LEY" +
            "7yoT9njDsTTdBIjC2cCzVJ3Tlnh95fsKe2SpFA6fmcSFOyPVbD4Mw6Gkk7b/94NUcpOmJrYS2X9b1pTWsdHYOxBSD6n/vweCg5T47HcRb6rtlk/caA+U+OFq" +
            "DakUnDN5oy3j3nbrZcJZKBZWn31Ye/maXpKccrFPsmfuDY6ds7Tupn7ZXcqzGy6f/2DBXi1owMOIyuCJwx/Rr75mR6XsY3GOTolfq2XXuSzLdjPi6NamIOpA" +
            "7BTKX8Ak87zzswOmPJ/9xkH/3G09aKHYqKQLn3tuyAmgM+fWxmepJ3DNCb3Yp4eudxk6kd2u6D895XZy82SbTrzJM+4AW/3ntbM5kXcTl2T4n8sKnAscclov" +
            "xFDb+/Ckb2x2Fky63hLIgnN3CHqnSdw+vg54yAAAAQYAAcgJP/6LCGD7n+XXlXS4pm83kdFIoDVI21NR8BEZr8B739VrofeD7VX+5tXVcUBRTF+7dn+nxlja" +
            "Xi6VTRX+CsXvECWLVZkRoZ4NfELyf2/bah9ALy3HWPyx6qPjV0zBnA3y1KZnxXt7S3IJxmGQfoD5d6Y+hNCSRtAPLaVbngWSkXGAWTv9BbAd0UgekHa815dn" +
            "eYSbb8h77lm8/2wDpb7Nl2mn7fHmDWPj9rspGetlEsFy+Gjxl+zW30VgnZ14/ua4RLHSKvXIk394PeWUoGTePF1bsE9yaP2qnvL1fyPS4523A/7gRMomtH12" +
            "ODM9WAPR2SPgArdMWd4Jea0Dc0WpISfIAAABEQAJogJP/0ywhv7FQOOJFdu8dCvFyHq7i3C3e9VrDftsKe1bNFO0wF1f+gtHxFqxjk7X/u0GbkIDiVLxnHly" +
            "tveMTvvaztfMIG8mOcRBzW5+XPWBs+XuxCfK0OjPIcmxTIBX2A+4IG7ezPaeMGQ5kBNppRDs/BZNgL4U+xcrZv5pdLHcm0r78q4M5pVbu+A2QWbSwuiEHDF9" +
            "DfSaR6c1rxZnQHeOlTs5dhpiplp5HaEBBttZdWkcS6Ci2Ne0Q8RdwtOWQc3aHZ0f5eXrSDxE0WYzSRoiw6IVWEQ8pSOjKY8lodJAN5EhKUz6IyNpqxiWH2MJ" +
            "1Q/UnVZxAN7xs2wlfvf3yAgf+ENxRSll74GMrKqUgAAAAtICAcQOJJ19xDAYxLaiU4mmXwtxB6y47+Jka+uIz4knj0Cy2M9Ntf1Wudp++y8bkChwwFF4lADG" +
            "xTrtf1UH5FQQbABBUSx0p0G6Ccn3421vkdKlWBeHSyOvXwQ20lKKFv+jgu/mYles0Tw3qldZNUPNTeH4hIhsM7Q9m2MyOgv3qz5mioGgq/KTslYhMXSd57Sp" +
            "a7Pah/Wo3NRVyddGaJYQq861jA/4jOazpF+K64ZY9psYNEfUXaCmPc3EBWmJB/DBGVWCd2vKjRkj4wOzEIOJ79yddbEefHE7Lyu42OLjHTJvRTjbRxDel+uO" +
            "8XwQC7nPh9M/K8UctgFUGve8Lya6dP5m4UnclX/ghANivMH9GQuBAmflTSHHw4wrojcClLg9TcNNmrevv+sNVeLZYdLkT8IaqJgbDl/9Yt/9xP26AxAp8Wm/" +
            "sfDX3ibBDkPH3T7p9r7aWDfTFBPcqYrxSeHh4M4YHAqMfqtM1me4Xl7cApp/iVMqu66byxG+Op4AMJjYpko/YLiQc6jVvqQ3XqrpR0O/cNS4qHoDb20jqC9o" +
            "7frjtaRnX8VE5IczKzlmp9h5Wb1PMzgOUKlvbAmFzeBk+W8fCM5mYWcxT0waXCkLHEAUQvFRSP5yLz/Hh5zwaZiL/yTeauVvo0M39etL/HWr02NkuOz9Td6z" +
            "pxw/u0eSS4CUwqZ7tBU6jtp6k+5J6TNIFYT0GZlBNa0y1SLT1U89A4a+hjGzG0Q6b1jEusl9kNcuApbgAwH1z08wJGo4nNbzvlBJEBWYcjHz8qFUlHZ/Sy2G" +
            "DC05I+BXa0WGXr50EShCvSokOMBuYSSKziZZIjWJPS41WgmWATHmkdlzsppAaEjd/xuh3/rS9XAvSP4l46OEE7JzDPpXr6/glcWVhQ+R0G4Q22nmOTAOxDgG" +
            "vuvp4eDWFRlnzfnZhRoVNcNSlQ8PrKLnr8hGqJ5uCRazQrBgvgAAAs8CCaEDnJ/djEBYCfyxtZJWhXe8Kk/0TuXpaAezuZyv+cF+ae3MBX9vmyAk2nRN0bgY" +
            "A2hI/f+bDEyKbSrxYEyyjPuoNUy0YMZ1KwpL21SaHEmz/eCggb4UmERdkqEv+o28Pz6scYCNGfYgixsi7hI+CqkxQ5rBofrRamuItx6XwWaNW266rEmcgO7W" +
            "gfkpFS0qLPsPNmdLwOMVc/tpqUOqVmvuMtERSq7hsWIKSuHP7dgFK/617zV7uQMzSOujBdyCBZquTcLvu7MWV8QvkkAhZbPOtZGxNcunQvFJCRG0C71/vuoF" +
            "Rj7/QyjrWue0+HMhfHOaS6Myym5wRjKwQ73J2eulC+PJFncHGy/pHo54qOdbcdAATTEIEGq1I29kDvE8pNSUwlqn4oZVZETJa1xcL4IM0TySMb7KxNQiI2Ho" +
            "IDitnORSvEhtgOEVqYIpmdTezdEGYklA6oEuEdgUz0HHa03/L0GJuV8SNQIidp8ZMG68kuXbRVew5GG+kmmWnHrx37/8oDeMEiVAOxYiJTvvYRs9foAuk9BX" +
            "DG+6nVseZixI4ihlCLFszKP5dXoGxtu96HegmlPmJQTqhPahzG74ElMLbEVnUu8HQ7+lBx0F28bQrbr7t+S02svFI4nNUSAHCcZnCXz+qxSSkf4YkKhXAbGn" +
            "VsGWLH0c/WI1ZEkiTJiKHJrv1Y+8I6WVy1LPtgSl74nbUSlyJhNYrTXZPVJdfqa/D/jE6BsMrFTbIdrxODBBsQ55JsIvUBdS7eh7QqIuEVH5pao9Ty/xQH5W" +
            "Hzy3a3qCuRhL6jxkfeznwQHB7Z4wCujE1252tSvJBKfsDzCnmPUmL8SFRrZ2JOEaqxQtIf4W6haBfB+oimAL6UG39W1fLSxLvLgFFVodEOps7mKLp7gR9kFS" +
            "XQQias3NKk2qltKTD+sRyoiMnd4Ll+yqCY6Kw5Ks8kQOHTDUhc8o8AAAAZQCAcgoiXVfcY5A/s/nb16tY5EqZhTWdMvHz8P3xNIKPSp/sdkRGnJkYvqug4nB" +
            "AY2z9vLIa5WCySEt0NhnDKAj1RI7XQeBrORlJvNXyO41nltiNW+YMZWRMDOIm1fY2Lwbb1E4P6R6RSBEGQ6rHKut/0g2kTTsSNoC5YexR9nblx3D+tdRkgTg" +
            "9v/tG6EZI+HPtLTA3EL1syIHQim56hO9Wh06WE8r5C3DbknfQlsu2leLrZTW/xIlDOqJtIxfUNLWQxqAC9dZp4ftyfXawl/hpqeoI/XmsQQvIfBjF5mKTu09" +
            "UwQMnOwZfWDlZdVQLtnwNUacSW63BAyh3ZEkoN07BBEy5jzffIp8HAhZ6RZ1xvQzpB+1PdS5CfHuA4uxb+mqZzobfjPYg8yS+yGSFRCAOXcN2N1KH+pSdXyA" +
            "RlC8d4jSM6ZfF3EbKzGSeB9MOUleX2exdYk3dBI5rYHo9+5x9Exnn7EHs/JCSBxGxJiYeGGRlugjr0rdIhkgpt2wkFW+DePk7ZSa9/76pkSfVXs9rxsJ/AAA" +
            "AZICCaIKaXX2ixyA/uKJ7gW7127iqG/ptYA/PtQnzplE/zfYrotzJD4YdM3KIznOdK3krRDU4L2ltn0DEfDARBCTiOdjqa3YWKI/kcpDbOUo+RHK2r6tdshb" +
            "YNAErd442DqgO8qiDJf13IrMavSv8IrTPgTKJex+MTq14Z76u2gFvZlIsVWlxmIghm1Ab+jdq/j3W5ykWMBt26apszhCLXnwWnoJcpRyuBLzkfaSQ5zfjKU7" +
            "1bPztTmFGu004oj7pKC+UkoOyKOu5m4gIACdZbH/9/25SwU7F1JBoaNOnAYOVV8hRHIOVCeKVVwMYTLGYzCvelulRAN7DCYwISfELPJPjIvAOAL+GUdR0Y6l" +
            "CZPiK2zGox/1/s9OkOD2EQr6yJWJlhiq4c8I2VUtt8gEevw7SJ+DWqrUlCaNZDUs92hhoWCMxW9QQigr3cyyf6sn2E+l9kJIEuDd1faJUgmDepOZLi3NZght" +
            "Ka63ICh+PCSNcBVYXFEFmDt+z32uQRKoX2HQf55mThITg4uA9EhoOfMJ9lgAAAE5AAHIIb/X0iwhgP4SBGyuzUjVgkMtf/7x1X5s+ofqhX+EkVRT6jYRmAM+" +
            "QU6N2chKIFEuzd9YHyqHI7pf52HthTY84MTKXm750ufMlUcOqaPu457NdCKSHo5alOwci+UwJNQXE39BdJeBKZj+LADTU5S3txa6ZTXxKg8Lp++KhySY0ZYW" +
            "ABQB+mWiN9bz/Jo/XU2IPcQLSMxoxWJnPA9zPxSpqjckntFQ6WDSLC8IJn0QjQzhD6NFpfUdCFItKKxF8X3lF1vbj2IaHofjPNsFRrNXKt/Eca5w/HVR61Qj" +
            "iZoNr4XFV2ufoI7bBazTmrpvpgcag8F0qWAsw9lDdbS2Cx3QJqjWZ+Rw5jpOFcF0bqIBV1W34R/ZscWoXljKiMGKR0YnkWMTCP2yu0vhPi1leizBzMWoheo/" +
            "YAAAAWMACaIIb/X2ywhg/Ls3//Hty/leWcB0+mVuqxXvdydEVqZv4haPcCBbOUUy7HX0qN/jh1Sm+urswvBLat5KE24Nw84yel0cYO5LiLvtpW6Tjj12H6JR" +
            "UP8W/vjosQZhNuNCYi0QSo01fLLJ9GtCDctDs7bD59GDPS7ppTxW6X8I0DwxIiVlkfeIsF35Lb+mtSStpT38+WJBTm/DomqkYX6Oza7GFr0+WfYHsNBUYecC" +
            "lk/0gpdrihxuGmDaPLF3lQgl1NPE8H1S1M59yBmkjRXLcTQq+Cgvn5QoQ0Mjzyn8E3vyRZnAk2QkckOPswOBwFnAVYX+tzVR0auV/eCDesweX+UPZz/6Ef//" +
            "/7Siz/73lEx9C69/237DaBk9n1C0fmO6ZMD1N9FrAtni+MXMFZwH9WevMGHCvRGtPfItNqRJNM9+oq3nJldE0FiJKilWRcP7gRajNiV/AkYLwLzhoDVnRswI" +
            "AAABRwAByDCLX/cYQ/tnQdwIB6UG+8yL2j96t/mp8YyoXhPwHRMUPxj90isgvKsG7AimlQ2ndy1W9lyTamUnhdtfF6+bmSG8fotPNv6IRArjyaiw4Lw/NzaK" +
            "yuuE9/N+gYOl9/32fMuRIKlBugtR0ezi7BKf2O2UWtoKwhCF5K2o21rxd2ZZhUJxvZqASeEDbIruqaYT/VfCpb8LNUDdRr3hj5z+762ch6i4AxF6tyNHDJj1" +
            "vLr7WLoWaZAwBjTdfqrL/u6wam3V3FTn/xG+GcRdxU7LOHYYec++xHRMWc8Ra95kJ/TVhijvYj/MhiwmJyznBiocLOlp2WNrfGMHaLJu2wW5UxH/UePmf0X/" +
            "r3oVu20LKbveShgxSE+Uy0SMiqXO6SOKjYR6MprSX/rIlYkH0sXvizlWo4O7it+T3NmUtEFBX+4BLjlbwAAAASoACaIMa3/aLCGA+5//3QyeeiXn+brKGe8D" +
            "yHZo3+jjxZGVH7jcohC8f09pLxtaLdl3Wxz4hblsgxr054qtZUdufYJoUyV5h9+h89dd/4YrBj/8gLBx6yQOKtiEd2HwOiIIuHgBC0SkH8NBRe8ztr8UnMm7" +
            "JTr6zvGi97jr7Y0WP0Nla3nGdkf4Xe89yIvQnu8+09gJuDP9fc9CQ/mLfg7eByhUNLm63BQE8OyJyIKfvHB4Nz8kQ7X9ETt6rBAH0dwcCy4ni+VLGhruW5HC" +
            "2EAOyA+5HIaITZrEt/tmD9ouspxIh7tlMMM6W+/idBZDLApiBvjPMeFYo8xOFuZUYhsZpY2wf61Dvvan2aiOn1bozX1jkzkWBjEY2rIGOp3aE3xMjmz8R1vS" +
            "LySDAAAEGm1vb3YAAABsbXZoZAAAAAAAAAAAAAAAAAAST4AADNFAAAEAAAEAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAQAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIAAANEdHJhawAAAFx0a2hkAAAAAwAAAAAAAAAAAAAAAQAAAAAADNFAAAAAAAAAAAAAAAAAAAAAAAABAAAA" +
            "AAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAQAAAAACAAAAAYAAAAAAAJGVkdHMAAAAcZWxzdAAAAAAAAAABAAzRQAADqYAAAQAAAAACvG1kaWEAAAAgbWRo" +
            "ZAAAAAAAAAAAAAAAAAAST4AADqYAVcQAAAAAAC1oZGxyAAAAAAAAAAB2aWRlAAAAAAAAAAAAAAAAVmlkZW9IYW5kbGVyAAAAAmdtaW5mAAAAFHZtaGQAAAAB" +
            "AAAAAAAAAAAAAAAkZGluZgAAABxkcmVmAAAAAAAAAAEAAAAMdXJsIAAAAAEAAAInc3RibAAAAUdzdHNkAAAAAAAAAAEAAAE3aHZjMQAAAAAAAAABAAAAAAAA" +
            "AAAAAAAAAAAAAACAAGAASAAAAEgAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABj//wAAAKNodmNDAQFgAAAAkAAAAAAAHvAA/P34" +
            "+AAADwSgAAEAOEABDBH//wFgAAADAJAAAAMAAAMAHpWYFb8eIAAYKLLgwEAAABPxAAADAAADA9GgEAAMFAEKVm6QoQABACdCAQEBYAAAAwCQAAADAAADAB6g" +
            "ECBhZZWaSTK4BAAAD6AAAJxAUBCiAAEACEQBxXGhFQCgJwABAAlOAbAEBA0AEIAAAAAqbGh2QwHwAPzPAqEAAQAKQgkOhZJMrgBQMKIAAQAIRAlIVxgRUAoA" +
            "AAAUYnRydAAAAAAAAWT+AAFk/gAAABhzdHRzAAAAAAAAAAEAAAAIAAHUwAAAABRzdHNzAAAAAAAAAAEAAAABAAAASGN0dHMAAAAAAAAABwAAAAEAA6mAAAAA" +
            "AQAHUwAAAAABAAOpgAAAAAIAAAAAAAAAAQADqYAAAAABAAAAAAAAAAEAAdTAAAAAHHN0c2MAAAAAAAAAAQAAAAEAAAAIAAAAAQAAADRzdHN6AAAAAAAAAAAA" +
            "AAAIAAAMzQAABJUAAAI+AAACHwAABakAAAMuAAACpAAAAnkAAAAUc3RjbwAAAAAAAAABAAAALAAAAGJ1ZHRhAAAAWm1ldGEAAAAAAAAAIWhkbHIAAAAAAAAA" +
            "AG1kaXJhcHBsAAAAAAAAAAAAAAAALWlsc3QAAAAlqXRvbwAAAB1kYXRhAAAAAQAAAABMYXZmNjMuMTYuMTAw",
        )
    }
}
