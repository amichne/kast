package shop

class Bargain extends Offer {
  def amount(): Int = Price.tax()

  def rings(bell: Bell): Int = bell(2)
}
