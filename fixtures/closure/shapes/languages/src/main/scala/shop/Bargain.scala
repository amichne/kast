package shop

class Bargain extends Offer {
  def amount(): Int = Price.tax()
}
